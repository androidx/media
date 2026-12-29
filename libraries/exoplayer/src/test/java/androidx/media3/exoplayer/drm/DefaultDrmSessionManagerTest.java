/*
 * Copyright (C) 2020 The Android Open Source Project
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
import static com.google.common.collect.MoreCollectors.onlyElement;
import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.media.ResourceBusyException;
import android.os.Looper;
import androidx.media3.common.C;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.drm.DrmSessionManager.DrmSessionReference;
import androidx.media3.exoplayer.drm.ExoMediaDrm.AppManagedProvider;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.test.utils.FakeExoMediaDrm;
import androidx.media3.test.utils.TestUtil;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSystemClock;

/** Tests for {@link DefaultDrmSessionManager} and {@link DefaultDrmSession}. */
// TODO: Test more branches:
// - Different sources for licenseServerUrl.
// - Multiple acquisitions & releases for same keys -> multiple requests.
// - Key denial.
@RunWith(AndroidJUnit4.class)
public class DefaultDrmSessionManagerTest {

  private static final UUID DRM_SCHEME_UUID =
      UUID.nameUUIDFromBytes(TestUtil.createByteArray(7, 8, 9));
  private static final ImmutableList<DrmInitData.SchemeData> DRM_SCHEME_DATAS =
      ImmutableList.of(
          new DrmInitData.SchemeData(
              DRM_SCHEME_UUID, MimeTypes.VIDEO_MP4, /* data= */ TestUtil.createByteArray(1, 2, 3)));
  private static final Format FORMAT_WITH_DRM_INIT_DATA =
      new Format.Builder().setDrmInitData(new DrmInitData(DRM_SCHEME_DATAS)).build();

  @Test(timeout = 10_000)
  public void acquireSession_triggersKeyLoadAndSessionIsOpened() throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);

    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(drmSession);

    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    assertThat(drmSession.queryKeyStatus())
        .containsExactly(FakeExoMediaDrm.KEY_STATUS_KEY, FakeExoMediaDrm.KEY_STATUS_AVAILABLE);
  }

  @Test(timeout = 10_000)
  public void acquireSession_retries_reportsMultipleLoadEvents() {
    FakeExoMediaDrm.LicenseServer licenseServer =
        new FakeExoMediaDrm.LicenseServer.Builder()
            .addAllowedSchemeDatas(DRM_SCHEME_DATAS)
            .setFailedRequestCount(1)
            .build();
    MediaDrmCallback clockAdvancingLicenseServer =
        new MediaDrmCallback() {
          private long requestDurationMs = 100;

          @Override
          public Response executeProvisionRequest(UUID uuid, ExoMediaDrm.ProvisionRequest request)
              throws MediaDrmCallbackException {
            ShadowSystemClock.advanceBy(requestDurationMs, TimeUnit.MILLISECONDS);
            requestDurationMs += 100;
            return licenseServer.executeProvisionRequest(uuid, request);
          }

          @Override
          public Response executeKeyRequest(UUID uuid, ExoMediaDrm.KeyRequest request)
              throws MediaDrmCallbackException {
            ShadowSystemClock.advanceBy(requestDurationMs, TimeUnit.MILLISECONDS);
            requestDurationMs += 100;
            return licenseServer.executeKeyRequest(uuid, request);
          }
        };

    DrmSessionEventListener.EventDispatcher eventDispatcher =
        new DrmSessionEventListener.EventDispatcher();
    DrmSessionEventListener drmSessionEventListener = mock(DrmSessionEventListener.class);
    eventDispatcher.addEventListener(Util.createHandlerForCurrentLooper(), drmSessionEventListener);

    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .build(/* mediaDrmCallback= */ clockAdvancingLicenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ eventDispatcher, FORMAT_WITH_DRM_INIT_DATA));

    ArgumentCaptor<KeyRequestInfo> keyRequestInfoCaptor =
        ArgumentCaptor.forClass(KeyRequestInfo.class);
    // Wait for the key load event to propagate
    while (keyRequestInfoCaptor.getAllValues().isEmpty()) {
      ShadowLooper.idleMainLooper();
      verify(drmSessionEventListener, atLeast(0))
          .onDrmKeysLoaded(
              /* windowIndex= */ anyInt(),
              /* mediaPeriodId= */ any(),
              keyRequestInfoCaptor.capture());
    }

    assertThat(keyRequestInfoCaptor.getValue().loadInfos).hasSize(2);
    assertThat(keyRequestInfoCaptor.getValue().loadInfos.get(0).bytesLoaded).isEqualTo(0);
    assertThat(keyRequestInfoCaptor.getValue().loadInfos.get(0).loadDurationMs).isEqualTo(100);
    assertThat(keyRequestInfoCaptor.getValue().loadInfos.get(1).bytesLoaded).isGreaterThan(0);
    // First request takes 100ms, and the retry 200ms, so 300ms in total.
    assertThat(keyRequestInfoCaptor.getValue().loadInfos.get(1).loadDurationMs).isEqualTo(300);

    // Assert the retry is 'immediate'
    assertThat(
            keyRequestInfoCaptor.getValue().loadInfos.get(0).elapsedRealtimeMs
                - keyRequestInfoCaptor.getValue().loadInfos.get(0).loadDurationMs)
        .isEqualTo(
            keyRequestInfoCaptor.getValue().loadInfos.get(1).elapsedRealtimeMs
                - keyRequestInfoCaptor.getValue().loadInfos.get(1).loadDurationMs);

    // Assert that the load task IDs and URIs are the same for each retry.
    assertThat(
            keyRequestInfoCaptor.getValue().loadInfos.stream()
                .map(eventInfo -> eventInfo.loadTaskId)
                .distinct()
                .collect(onlyElement()))
        .isAtLeast(0);
    assertThat(
            keyRequestInfoCaptor.getValue().loadInfos.stream()
                .map(eventInfo -> eventInfo.dataSpec.uri)
                .distinct()
                .collect(onlyElement()))
        .isEqualTo(FakeExoMediaDrm.LICENSE_SERVER_URI);

    drmSession.release(eventDispatcher);
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void keepaliveEnabled_sessionsKeptForRequestedTime() throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .setSessionKeepaliveMs(10_000)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(drmSession);

    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    drmSession.release(/* eventDispatcher= */ null);
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    ShadowLooper.idleMainLooper(10, SECONDS);
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);
  }

  @Test(timeout = 10_000)
  public void keepaliveDisabled_sessionsReleasedImmediately() throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(drmSession);
    drmSession.release(/* eventDispatcher= */ null);

    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);
  }

  @Test(timeout = 10_000)
  public void managerRelease_allKeepaliveSessionsImmediatelyReleased() throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .setSessionKeepaliveMs(10_000)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(drmSession);
    drmSession.release(/* eventDispatcher= */ null);

    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    drmSessionManager.release();
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);
  }

  @Test(timeout = 10_000)
  public void managerRelease_keepaliveDisabled_doesntReleaseAnySessions() throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(drmSession);
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);

    // Release the manager, the session should still be open (though it's unusable because
    // the underlying ExoMediaDrm is released).
    drmSessionManager.release();
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
  }

  @Test(timeout = 10_000)
  public void managerRelease_mediaDrmNotReleasedUntilLastSessionReleased() throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    FakeExoMediaDrm exoMediaDrm = new FakeExoMediaDrm.Builder().build();
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(DRM_SCHEME_UUID, new AppManagedProvider(exoMediaDrm))
            .setSessionKeepaliveMs(10_000)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    drmSessionManager.release();

    // The manager is now in a 'releasing' state because the session is still active - so the
    // ExoMediaDrm instance should still be active (with 1 reference held by this test, and 1 held
    // by the manager).
    assertThat(exoMediaDrm.getReferenceCount()).isEqualTo(2);

    // And re-preparing the session shouldn't acquire another reference.
    drmSessionManager.prepare();
    assertThat(exoMediaDrm.getReferenceCount()).isEqualTo(2);
    drmSessionManager.release();

    drmSession.release(/* eventDispatcher= */ null);

    // The final session has been released, so now the ExoMediaDrm should be released too.
    assertThat(exoMediaDrm.getReferenceCount()).isEqualTo(1);

    // Re-preparing the fully released manager should now acquire another ExoMediaDrm reference.
    drmSessionManager.prepare();
    assertThat(exoMediaDrm.getReferenceCount()).isEqualTo(2);
    drmSessionManager.release();

    exoMediaDrm.release();
  }

  // https://github.com/google/ExoPlayer/issues/9193
  @Test(timeout = 10_000)
  public void
      managerReleasedBeforeSession_keepaliveEnabled_managerOnlyReleasesOneKeepaliveReference()
          throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    FakeExoMediaDrm exoMediaDrm = new FakeExoMediaDrm.Builder().build();
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(DRM_SCHEME_UUID, new AppManagedProvider(exoMediaDrm))
            .setSessionKeepaliveMs(10_000)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(drmSession);

    // Release the manager (there's still an explicit reference to the session from acquireSession).
    // This should immediately release the manager's internal keepalive session reference.
    drmSessionManager.release();
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);

    // Ensure the manager doesn't release a *second* keepalive session reference after the timer
    // expires.
    ShadowLooper.idleMainLooper(10, SECONDS);
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);

    // Release the explicit session reference.
    drmSession.release(/* eventDispatcher= */ null);
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);
  }

  @Test(timeout = 10_000)
  public void maxConcurrentSessionsExceeded_allKeepAliveSessionsEagerlyReleased() throws Exception {
    maxConcurrentSessionsExceededAllKeepAliveSessionsEagerlyReleased(
        /* throwNoSuchMethodErrorForResourceBusy= */ false);
  }

  /** Testing workarounds for b/291440132. */
  @Config(sdk = 34)
  @Test(timeout = 10_000)
  public void maxConcurrentSessionsExceeded_allKeepAliveSessionsEagerlyReleased_noSuchMethodError()
      throws Exception {
    maxConcurrentSessionsExceededAllKeepAliveSessionsEagerlyReleased(
        /* throwNoSuchMethodErrorForResourceBusy= */ true);
  }

  private static void maxConcurrentSessionsExceededAllKeepAliveSessionsEagerlyReleased(
      boolean throwNoSuchMethodErrorForResourceBusy) {
    ImmutableList<DrmInitData.SchemeData> secondSchemeDatas =
        ImmutableList.of(DRM_SCHEME_DATAS.get(0).copyWithData(TestUtil.createByteArray(4, 5, 6)));
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS, secondSchemeDatas);
    Format secondFormatWithDrmInitData =
        new Format.Builder().setDrmInitData(new DrmInitData(secondSchemeDatas)).build();
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid ->
                    new FakeExoMediaDrm.Builder()
                        .setMaxConcurrentSessions(1)
                        .throwNoSuchMethodErrorForProvisioningAndResourceBusy(
                            throwNoSuchMethodErrorForResourceBusy)
                        .build())
            .setSessionKeepaliveMs(10_000)
            .setMultiSession(true)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession firstDrmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(firstDrmSession);
    firstDrmSession.release(/* eventDispatcher= */ null);

    // All external references to firstDrmSession have been released, it's being kept alive by
    // drmSessionManager's internal reference.
    assertThat(firstDrmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    DrmSession secondDrmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, secondFormatWithDrmInitData));
    // The drmSessionManager had to release firstDrmSession in order to acquire secondDrmSession.
    assertThat(firstDrmSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);

    waitForOpenedWithKeys(secondDrmSession);
    assertThat(secondDrmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
  }

  @Test(timeout = 10_000)
  public void maxConcurrentSessionsExceeded_recoverableRetry_doesNotReportSessionManagerError() {
    ImmutableList<DrmInitData.SchemeData> secondSchemeDatas =
        ImmutableList.of(DRM_SCHEME_DATAS.get(0).copyWithData(TestUtil.createByteArray(4, 5, 6)));
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS, secondSchemeDatas);
    Format secondFormatWithDrmInitData =
        new Format.Builder().setDrmInitData(new DrmInitData(secondSchemeDatas)).build();
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid -> new FakeExoMediaDrm.Builder().setMaxConcurrentSessions(1).build())
            .setSessionKeepaliveMs(10_000)
            .setMultiSession(true)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession firstDrmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(firstDrmSession);
    firstDrmSession.release(/* eventDispatcher= */ null);

    DrmSessionEventListener eventListener = mock(DrmSessionEventListener.class);
    DrmSessionEventListener.EventDispatcher eventDispatcher =
        new DrmSessionEventListener.EventDispatcher();
    eventDispatcher.addEventListener(Util.createHandlerForCurrentLooper(), eventListener);
    DrmSession secondDrmSession =
        checkNotNull(
            drmSessionManager.acquireSession(eventDispatcher, secondFormatWithDrmInitData));
    waitForOpenedWithKeys(secondDrmSession);
    ShadowLooper.idleMainLooper();

    verify(eventListener, never()).onDrmSessionManagerError(anyInt(), any(), any());
    secondDrmSession.release(eventDispatcher);
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void preacquireSession_maxConcurrentSessionsExceeded_doesNotEvictPreacquired() {
    ImmutableList<DrmInitData.SchemeData> secondSchemeDatas =
        ImmutableList.of(DRM_SCHEME_DATAS.get(0).copyWithData(TestUtil.createByteArray(4, 5, 6)));
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS, secondSchemeDatas);
    Format secondFormatWithDrmInitData =
        new Format.Builder().setDrmInitData(new DrmInitData(secondSchemeDatas)).build();
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid -> new FakeExoMediaDrm.Builder().setMaxConcurrentSessions(1).build())
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .setMultiSession(true)
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    AtomicBoolean firstKeysLoaded = new AtomicBoolean();
    DrmSessionEventListener.EventDispatcher firstEventDispatcher =
        new DrmSessionEventListener.EventDispatcher();
    firstEventDispatcher.addEventListener(
        Util.createHandlerForCurrentLooper(),
        new DrmSessionEventListener() {
          @Override
          public void onDrmKeysLoaded(
              int windowIndex,
              MediaSource.@Nullable MediaPeriodId mediaPeriodId,
              KeyRequestInfo keyRequestInfo) {
            firstKeysLoaded.set(true);
          }
        });
    DrmSessionReference firstReference =
        drmSessionManager.preacquireSession(firstEventDispatcher, FORMAT_WITH_DRM_INIT_DATA);
    while (!firstKeysLoaded.get()) {
      ShadowLooper.idleMainLooper();
    }
    DrmSessionEventListener secondEventListener = mock(DrmSessionEventListener.class);
    DrmSessionEventListener.EventDispatcher secondEventDispatcher =
        new DrmSessionEventListener.EventDispatcher();
    secondEventDispatcher.addEventListener(
        Util.createHandlerForCurrentLooper(), secondEventListener);

    DrmSessionReference secondReference =
        drmSessionManager.preacquireSession(secondEventDispatcher, secondFormatWithDrmInitData);
    ShadowLooper.idleMainLooper();

    ArgumentCaptor<Exception> errorCaptor = ArgumentCaptor.forClass(Exception.class);
    verify(secondEventListener).onDrmSessionManagerError(anyInt(), any(), errorCaptor.capture());
    assertThat(errorCaptor.getValue()).isInstanceOf(ResourceBusyException.class);
    DrmSession firstSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    assertThat(firstSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    assertThat(licenseServer.getReceivedSchemeDatas()).hasSize(1);
    firstSession.release(/* eventDispatcher= */ null);
    firstReference.release();
    secondReference.release();
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void acquireSession_unrecoverableResourceBusy_transitionsToErrorAndNotifies() {
    ImmutableList<DrmInitData.SchemeData> secondSchemeDatas =
        ImmutableList.of(DRM_SCHEME_DATAS.get(0).copyWithData(TestUtil.createByteArray(4, 5, 6)));
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS, secondSchemeDatas);
    Format secondFormatWithDrmInitData =
        new Format.Builder().setDrmInitData(new DrmInitData(secondSchemeDatas)).build();
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid -> new FakeExoMediaDrm.Builder().setMaxConcurrentSessions(1).build())
            .setSessionKeepaliveMs(10_000)
            .setMultiSession(true)
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession firstSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(firstSession);
    DrmSessionEventListener eventListener = mock(DrmSessionEventListener.class);
    DrmSessionEventListener.EventDispatcher eventDispatcher =
        new DrmSessionEventListener.EventDispatcher();
    eventDispatcher.addEventListener(Util.createHandlerForCurrentLooper(), eventListener);

    DrmSession secondSession =
        checkNotNull(
            drmSessionManager.acquireSession(eventDispatcher, secondFormatWithDrmInitData));
    ShadowLooper.idleMainLooper();

    assertThat(firstSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    assertThat(secondSession.getState()).isEqualTo(DrmSession.STATE_ERROR);
    assertThat(secondSession.getError()).hasCauseThat().isInstanceOf(ResourceBusyException.class);
    ArgumentCaptor<Exception> errorCaptor = ArgumentCaptor.forClass(Exception.class);
    verify(eventListener).onDrmSessionManagerError(anyInt(), any(), errorCaptor.capture());
    assertThat(errorCaptor.getValue()).isInstanceOf(ResourceBusyException.class);
    firstSession.release(/* eventDispatcher= */ null);
    secondSession.release(eventDispatcher);
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void onProvisionCompleted_sessionReleasedWhileQueued_doesNotReopen() {
    ImmutableList<DrmInitData.SchemeData> secondSchemeDatas =
        ImmutableList.of(DRM_SCHEME_DATAS.get(0).copyWithData(TestUtil.createByteArray(4, 5, 6)));
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS, secondSchemeDatas);
    Format secondFormatWithDrmInitData =
        new Format.Builder().setDrmInitData(new DrmInitData(secondSchemeDatas)).build();
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid -> new FakeExoMediaDrm.Builder().setProvisionsRequired(1).build())
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .setMultiSession(true)
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    AtomicReference<@Nullable DrmSession> firstSessionRef = new AtomicReference<>();
    AtomicReference<@Nullable DrmSession> secondSessionRef = new AtomicReference<>();
    DrmSessionEventListener.EventDispatcher firstEventDispatcher =
        new DrmSessionEventListener.EventDispatcher();
    DrmSessionEventListener.EventDispatcher secondEventDispatcher =
        new DrmSessionEventListener.EventDispatcher();
    firstEventDispatcher.addEventListener(
        Util.createHandlerForCurrentLooper(),
        new DrmSessionEventListener() {
          @Override
          public void onDrmSessionAcquired(
              int windowIndex, MediaSource.@Nullable MediaPeriodId mediaPeriodId, int state) {
            @Nullable DrmSession secondSession = secondSessionRef.get();
            if (secondSession != null && secondSession.getState() != DrmSession.STATE_RELEASED) {
              secondSession.release(secondEventDispatcher);
            }
          }
        });
    secondEventDispatcher.addEventListener(
        Util.createHandlerForCurrentLooper(),
        new DrmSessionEventListener() {
          @Override
          public void onDrmSessionAcquired(
              int windowIndex, MediaSource.@Nullable MediaPeriodId mediaPeriodId, int state) {
            @Nullable DrmSession firstSession = firstSessionRef.get();
            if (firstSession != null && firstSession.getState() != DrmSession.STATE_RELEASED) {
              firstSession.release(firstEventDispatcher);
            }
          }
        });

    DrmSession firstSession =
        checkNotNull(
            drmSessionManager.acquireSession(firstEventDispatcher, FORMAT_WITH_DRM_INIT_DATA));
    firstSessionRef.set(firstSession);
    DrmSession secondSession =
        checkNotNull(
            drmSessionManager.acquireSession(secondEventDispatcher, secondFormatWithDrmInitData));
    secondSessionRef.set(secondSession);
    while (firstSession.getState() != DrmSession.STATE_OPENED_WITH_KEYS
        && secondSession.getState() != DrmSession.STATE_OPENED_WITH_KEYS) {
      ShadowLooper.idleMainLooper();
    }
    ShadowLooper.idleMainLooper();

    assertThat(ImmutableList.of(firstSession.getState(), secondSession.getState()))
        .containsExactly(DrmSession.STATE_OPENED_WITH_KEYS, DrmSession.STATE_RELEASED);
    if (firstSession.getState() != DrmSession.STATE_RELEASED) {
      firstSession.release(firstEventDispatcher);
    }
    if (secondSession.getState() != DrmSession.STATE_RELEASED) {
      secondSession.release(secondEventDispatcher);
    }
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void keepaliveEnabled_unopenedSessionReleased_releasesImmediately() {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid -> new FakeExoMediaDrm.Builder().setProvisionsRequired(1).build())
            .setSessionKeepaliveMs(10_000)
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession pendingSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    assertThat(pendingSession.getState()).isEqualTo(DrmSession.STATE_OPENING);

    pendingSession.release(/* eventDispatcher= */ null);

    assertThat(pendingSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void keepaliveEnabled_errorSessionReleased_releasesImmediately() {
    ImmutableList<DrmInitData.SchemeData> secondSchemeDatas =
        ImmutableList.of(DRM_SCHEME_DATAS.get(0).copyWithData(TestUtil.createByteArray(4, 5, 6)));
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS, secondSchemeDatas);
    Format secondFormat =
        new Format.Builder().setDrmInitData(new DrmInitData(secondSchemeDatas)).build();
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid -> new FakeExoMediaDrm.Builder().setMaxConcurrentSessions(1).build())
            .setSessionKeepaliveMs(10_000)
            .setMultiSession(true)
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession firstSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(firstSession);
    DrmSession failedSession =
        checkNotNull(drmSessionManager.acquireSession(/* eventDispatcher= */ null, secondFormat));
    assertThat(failedSession.getState()).isEqualTo(DrmSession.STATE_ERROR);

    failedSession.release(/* eventDispatcher= */ null);

    assertThat(failedSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);
    firstSession.release(/* eventDispatcher= */ null);
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void onProvisionCompleted_preacquiredSessionAlsoAcquiredThenReleased_doesNotReleaseSelf() {
    ImmutableList<DrmInitData.SchemeData> secondSchemeDatas =
        ImmutableList.of(DRM_SCHEME_DATAS.get(0).copyWithData(TestUtil.createByteArray(4, 5, 6)));
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS, secondSchemeDatas);
    Format secondFormat =
        new Format.Builder().setDrmInitData(new DrmInitData(secondSchemeDatas)).build();
    FakeExoMediaDrm exoMediaDrm =
        new FakeExoMediaDrm.Builder().setMaxConcurrentSessions(1).setProvisionsRequired(1).build();
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(DRM_SCHEME_UUID, new AppManagedProvider(exoMediaDrm))
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .setMultiSession(true)
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession firstSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(firstSession);
    ShadowLooper.idleMainLooper();
    exoMediaDrm.resetProvisioning();

    DrmSessionReference secondPreacquiredReference =
        drmSessionManager.preacquireSession(/* eventDispatcher= */ null, secondFormat);
    shadowOf(Looper.getMainLooper()).runOneTask();
    DrmSession secondSession =
        checkNotNull(drmSessionManager.acquireSession(/* eventDispatcher= */ null, secondFormat));
    secondSession.release(/* eventDispatcher= */ null);
    while (secondSession.getState() == DrmSession.STATE_OPENING) {
      ShadowLooper.idleMainLooper();
    }

    assertThat(firstSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    assertThat(secondSession.getState()).isEqualTo(DrmSession.STATE_ERROR);
    assertThat(secondSession.getError()).hasCauseThat().isInstanceOf(ResourceBusyException.class);
    secondPreacquiredReference.release();
    firstSession.release(/* eventDispatcher= */ null);
    drmSessionManager.release();
    exoMediaDrm.release();
  }

  @Test(timeout = 10_000)
  public void maxConcurrentSessionsExceeded_allPreacquiredAndKeepaliveSessionsEagerlyReleased()
      throws Exception {
    maxConcurrentSessionsExceededAllPreacquiredAndKeepaliveSessionsEagerlyReleased(
        /* throwNoSuchMethodErrorForResourceBusy= */ false);
  }

  /** Testing workarounds for b/291440132. */
  @Config(sdk = 34)
  @Test(timeout = 10_000)
  public void
      maxConcurrentSessionsExceeded_allPreacquiredAndKeepaliveSessionsEagerlyReleased_noSuchMethodError()
          throws Exception {
    maxConcurrentSessionsExceededAllPreacquiredAndKeepaliveSessionsEagerlyReleased(
        /* throwNoSuchMethodErrorForResourceBusy= */ true);
  }

  private static void
      maxConcurrentSessionsExceededAllPreacquiredAndKeepaliveSessionsEagerlyReleased(
          boolean throwNoSuchMethodErrorForResourceBusy) {
    ImmutableList<DrmInitData.SchemeData> secondSchemeDatas =
        ImmutableList.of(DRM_SCHEME_DATAS.get(0).copyWithData(TestUtil.createByteArray(4, 5, 6)));
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS, secondSchemeDatas);
    Format secondFormatWithDrmInitData =
        new Format.Builder().setDrmInitData(new DrmInitData(secondSchemeDatas)).build();
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid ->
                    new FakeExoMediaDrm.Builder()
                        .setMaxConcurrentSessions(1)
                        .throwNoSuchMethodErrorForProvisioningAndResourceBusy(
                            throwNoSuchMethodErrorForResourceBusy)
                        .build())
            .setSessionKeepaliveMs(10_000)
            .setMultiSession(true)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSessionReference firstDrmSessionReference =
        checkNotNull(
            drmSessionManager.preacquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    DrmSession firstDrmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(firstDrmSession);
    firstDrmSession.release(/* eventDispatcher= */ null);

    // The direct reference to firstDrmSession has been released, it's being kept alive by both
    // firstDrmSessionReference and drmSessionManager's internal reference.
    assertThat(firstDrmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    DrmSession secondDrmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, secondFormatWithDrmInitData));
    // The drmSessionManager had to release both it's internal keep-alive reference and the
    // reference represented by firstDrmSessionReference in order to acquire secondDrmSession.
    assertThat(firstDrmSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);

    waitForOpenedWithKeys(secondDrmSession);
    assertThat(secondDrmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);

    // Not needed (because the manager has already released this reference) but we call it anyway
    // for completeness.
    firstDrmSessionReference.release();
    // Clean-up
    secondDrmSession.release(/* eventDispatcher= */ null);
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void prepare_forceSoftwareCryptoTrueWithWidevine_setsSecurityLevelL3() {
    FakeExoMediaDrm exoMediaDrm = new FakeExoMediaDrm.Builder().build();

    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, uuid -> exoMediaDrm)
            .setForceSoftwareCrypto(true)
            .build(mock(MediaDrmCallback.class));
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();

    assertThat(exoMediaDrm.getPropertyString("securityLevel")).isEqualTo("L3");
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void prepare_forceSoftwareCryptoTrueWithNonWidevine_doesNotSetSecurityLevel() {
    FakeExoMediaDrm exoMediaDrm = new FakeExoMediaDrm.Builder().build();

    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(DRM_SCHEME_UUID, uuid -> exoMediaDrm)
            .setForceSoftwareCrypto(true)
            .build(mock(MediaDrmCallback.class));
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();

    assertThrows(
        IllegalArgumentException.class, () -> exoMediaDrm.getPropertyString("securityLevel"));
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void prepare_forceSoftwareCryptoDefaultWithWidevine_doesNotSetSecurityLevel() {
    FakeExoMediaDrm exoMediaDrm = new FakeExoMediaDrm.Builder().build();

    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, uuid -> exoMediaDrm)
            // Default value for forceSoftwareCrypto is false.
            .build(mock(MediaDrmCallback.class));
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();

    assertThrows(
        IllegalArgumentException.class, () -> exoMediaDrm.getPropertyString("securityLevel"));
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void sessionReacquired_keepaliveTimeOutCancelled() throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .setSessionKeepaliveMs(10_000)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession firstDrmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(firstDrmSession);
    firstDrmSession.release(/* eventDispatcher= */ null);

    ShadowLooper.idleMainLooper(5, SECONDS);

    // Acquire a session for the same init data 5s in to the 10s timeout (so expect the same
    // instance).
    DrmSession secondDrmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    assertThat(secondDrmSession).isSameInstanceAs(firstDrmSession);

    // Let the timeout definitely expire, and check the session didn't get released.
    ShadowLooper.idleMainLooper(10, SECONDS);
    assertThat(secondDrmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
  }

  @Test(timeout = 10_000)
  public void preacquireSession_loadsKeysBeforeFullAcquisition() throws Exception {
    AtomicInteger keyLoadCount = new AtomicInteger(0);
    DrmSessionEventListener.EventDispatcher eventDispatcher =
        new DrmSessionEventListener.EventDispatcher();
    eventDispatcher.addEventListener(
        Util.createHandlerForCurrentLooper(),
        new DrmSessionEventListener() {
          @Override
          public void onDrmKeysLoaded(
              int windowIndex,
              MediaSource.@Nullable MediaPeriodId mediaPeriodId,
              KeyRequestInfo keyRequestInfo) {
            keyLoadCount.incrementAndGet();
          }
        });
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            // Disable keepalive
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();

    DrmSessionReference sessionReference =
        drmSessionManager.preacquireSession(eventDispatcher, FORMAT_WITH_DRM_INIT_DATA);

    // Wait for the key load event to propagate, indicating the pre-acquired session is in
    // STATE_OPENED_WITH_KEYS.
    while (keyLoadCount.get() == 0) {
      // Allow the key response to be handled.
      ShadowLooper.idleMainLooper();
    }

    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));

    // Without idling the main/playback looper, we assert the session is already in OPENED_WITH_KEYS
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    assertThat(keyLoadCount.get()).isEqualTo(1);

    // After releasing our concrete session reference, the session is held open by the pre-acquired
    // reference.
    drmSession.release(/* eventDispatcher= */ null);
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);

    // Releasing the pre-acquired reference allows the session to be fully released.
    sessionReference.release();
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);
  }

  @Test(timeout = 10_000)
  public void
      preacquireSession_releaseBeforeUnderlyingAcquisitionCompletesReleasesSessionOnceAcquired()
          throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            // Disable keepalive
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();

    DrmSessionReference sessionReference =
        drmSessionManager.preacquireSession(/* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA);

    // Release the pre-acquired reference before the underlying session has had a chance to be
    // constructed.
    sessionReference.release();

    // Acquiring the same session triggers a second key load (because the pre-acquired session was
    // fully released).
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED);

    waitForOpenedWithKeys(drmSession);

    drmSession.release(/* eventDispatcher= */ null);
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);
  }

  @Test(timeout = 10_000)
  public void preacquireSession_releaseManagerBeforeAcquisition_acquisitionDoesntHappen()
      throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            // Disable keepalive
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();

    DrmSessionReference sessionReference =
        drmSessionManager.preacquireSession(/* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA);

    // Release the manager before the underlying session has had a chance to be constructed. This
    // will release all pre-acquired sessions.
    drmSessionManager.release();

    // Allow the acquisition event to be handled on the main/playback thread.
    ShadowLooper.idleMainLooper();

    // Re-prepare the manager so we can fully acquire the same session, and check the previous
    // pre-acquisition didn't do anything.
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED);
    waitForOpenedWithKeys(drmSession);

    drmSession.release(/* eventDispatcher= */ null);
    // If the (still unreleased) pre-acquired session above was linked to the same underlying
    // session then the state would still be OPENED_WITH_KEYS.
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_RELEASED);

    // Release the pre-acquired session from above (this is a no-op, but we do it anyway for
    // correctness).
    sessionReference.release();
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void keyRefreshEvent_triggersKeyRefresh() throws Exception {
    FakeExoMediaDrm exoMediaDrm = new FakeExoMediaDrm.Builder().build();
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(DRM_SCHEME_UUID, new AppManagedProvider(exoMediaDrm))
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();

    DefaultDrmSession drmSession =
        (DefaultDrmSession)
            checkNotNull(
                drmSessionManager.acquireSession(
                    /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(drmSession);

    assertThat(licenseServer.getReceivedSchemeDatas()).hasSize(1);

    exoMediaDrm.triggerEvent(
        drmSession::hasSessionId,
        ExoMediaDrm.EVENT_KEY_REQUIRED,
        /* extra= */ 0,
        /* data= */ Util.EMPTY_BYTE_ARRAY);

    while (licenseServer.getReceivedSchemeDatas().size() == 1) {
      // Allow the key refresh event to be handled.
      ShadowLooper.idleMainLooper();
    }

    assertThat(licenseServer.getReceivedSchemeDatas()).hasSize(2);
    assertThat(ImmutableSet.copyOf(licenseServer.getReceivedSchemeDatas())).hasSize(1);

    drmSession.release(/* eventDispatcher= */ null);
    drmSessionManager.release();
    exoMediaDrm.release();
  }

  @Test(timeout = 10_000)
  public void keyRefreshEvent_whileManagerIsReleasing_triggersKeyRefresh() throws Exception {
    FakeExoMediaDrm exoMediaDrm = new FakeExoMediaDrm.Builder().build();
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(DRM_SCHEME_UUID, new AppManagedProvider(exoMediaDrm))
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();

    DefaultDrmSession drmSession =
        (DefaultDrmSession)
            checkNotNull(
                drmSessionManager.acquireSession(
                    /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(drmSession);

    assertThat(licenseServer.getReceivedSchemeDatas()).hasSize(1);

    drmSessionManager.release();

    exoMediaDrm.triggerEvent(
        drmSession::hasSessionId,
        ExoMediaDrm.EVENT_KEY_REQUIRED,
        /* extra= */ 0,
        /* data= */ Util.EMPTY_BYTE_ARRAY);

    while (licenseServer.getReceivedSchemeDatas().size() == 1) {
      // Allow the key refresh event to be handled.
      ShadowLooper.idleMainLooper();
    }

    assertThat(licenseServer.getReceivedSchemeDatas()).hasSize(2);
    assertThat(ImmutableSet.copyOf(licenseServer.getReceivedSchemeDatas())).hasSize(1);

    drmSession.release(/* eventDispatcher= */ null);
    exoMediaDrm.release();
  }

  @Test(timeout = 10_000)
  public void keyRefreshEvent_superseded_ignoresCompletedStaleResponse() throws Exception {
    FakeExoMediaDrm exoMediaDrm = new FakeExoMediaDrm.Builder().build();
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    AtomicInteger keyRequestCount = new AtomicInteger();
    MediaDrmCallback callback =
        new MediaDrmCallback() {
          @Override
          public Response executeProvisionRequest(UUID uuid, ExoMediaDrm.ProvisionRequest request)
              throws MediaDrmCallbackException {
            return licenseServer.executeProvisionRequest(uuid, request);
          }

          @Override
          public Response executeKeyRequest(UUID uuid, ExoMediaDrm.KeyRequest request)
              throws MediaDrmCallbackException {
            if (keyRequestCount.incrementAndGet() == 2) {
              // Return an invalid key response for the first renewal; if not ignored as stale,
              // FakeExoMediaDrm.provideKeyResponse throws IllegalArgumentException.
              return new Response(TestUtil.createByteArray(9, 9, 9));
            }
            return licenseServer.executeKeyRequest(uuid, request);
          }
        };
    AtomicInteger keysLoadedCount = new AtomicInteger();
    AtomicInteger errorCount = new AtomicInteger();
    DrmSessionEventListener.EventDispatcher eventDispatcher =
        new DrmSessionEventListener.EventDispatcher();
    eventDispatcher.addEventListener(
        Util.createHandlerForCurrentLooper(),
        new DrmSessionEventListener() {
          @Override
          public void onDrmKeysLoaded(
              int windowIndex,
              MediaSource.@Nullable MediaPeriodId mediaPeriodId,
              KeyRequestInfo keyRequestInfo) {
            keysLoadedCount.incrementAndGet();
          }

          @Override
          public void onDrmSessionManagerError(
              int windowIndex, MediaSource.@Nullable MediaPeriodId mediaPeriodId, Exception error) {
            errorCount.incrementAndGet();
          }
        });
    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(DRM_SCHEME_UUID, new AppManagedProvider(exoMediaDrm))
            .build(callback);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DefaultDrmSession drmSession =
        (DefaultDrmSession)
            checkNotNull(
                drmSessionManager.acquireSession(eventDispatcher, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(drmSession);
    ShadowLooper mainLooper = shadowOf(Looper.getMainLooper());
    mainLooper.idle();

    // Start the first renewal and wait until its future completes and enqueues its playback
    // callback before superseding it with a second renewal.
    drmSession.onMediaDrmEvent(ExoMediaDrm.EVENT_KEY_REQUIRED);
    while (mainLooper.isIdle()) {
      // Wait for the background renewal request to post its catchingAsync completion onto
      // mainLooper.
    }
    // Complete the catchingAsync future so FutureCallback.onSuccess is enqueued onto mainLooper
    // before superseding it.
    mainLooper.runOneTask();
    drmSession.onMediaDrmEvent(ExoMediaDrm.EVENT_KEY_REQUIRED);
    while (keysLoadedCount.get() < 2) {
      assertThat(errorCount.get()).isEqualTo(0);
      mainLooper.idle();
    }

    assertThat(keyRequestCount.get()).isEqualTo(3);
    assertThat(keysLoadedCount.get()).isEqualTo(2);
    assertThat(errorCount.get()).isEqualTo(0);
    assertThat(drmSession.getError()).isNull();
    drmSession.release(eventDispatcher);
    drmSessionManager.release();
    exoMediaDrm.release();
  }

  @Test(timeout = 10_000)
  public void keyRequest_retried_callsLoadErrorPolicyOnPlaybackThread() throws Exception {
    Thread playbackThread = Thread.currentThread();
    List<Thread> policyThreads = new CopyOnWriteArrayList<>();
    List<String> policyCalls = new CopyOnWriteArrayList<>();
    List<Long> retryTaskIds = new CopyOnWriteArrayList<>();
    List<Long> concludedTaskIds = new CopyOnWriteArrayList<>();
    LoadErrorHandlingPolicy recordingPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public int getMinimumLoadableRetryCount(int dataType) {
            policyThreads.add(Thread.currentThread());
            policyCalls.add("getMinimumLoadableRetryCount");
            return super.getMinimumLoadableRetryCount(dataType);
          }

          @Override
          public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
            policyThreads.add(Thread.currentThread());
            policyCalls.add("getRetryDelayMsFor");
            retryTaskIds.add(loadErrorInfo.loadEventInfo.loadTaskId);
            return 0;
          }

          @Override
          public void onLoadTaskConcluded(long loadTaskId) {
            policyThreads.add(Thread.currentThread());
            policyCalls.add("onLoadTaskConcluded");
            concludedTaskIds.add(loadTaskId);
          }
        };
    FakeExoMediaDrm.LicenseServer licenseServer =
        new FakeExoMediaDrm.LicenseServer.Builder()
            .addAllowedSchemeDatas(DRM_SCHEME_DATAS)
            .setFailedRequestCount(1)
            .build();
    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .setLoadErrorHandlingPolicy(recordingPolicy)
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();

    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    waitForOpenedWithKeys(drmSession);

    assertThat(ImmutableSet.copyOf(policyThreads)).containsExactly(playbackThread);
    assertThat(policyCalls)
        .containsExactly(
            "getMinimumLoadableRetryCount", "getRetryDelayMsFor", "onLoadTaskConcluded")
        .inOrder();
    assertThat(retryTaskIds).hasSize(1);
    assertThat(concludedTaskIds).containsExactlyElementsIn(retryTaskIds);
    drmSession.release(/* eventDispatcher= */ null);
    drmSessionManager.release();
  }

  @Test(timeout = 10_000)
  public void release_duringFailingKeyRequest_concludesOnPlaybackThread() {
    Thread playbackThread = Thread.currentThread();
    List<Thread> policyThreads = new CopyOnWriteArrayList<>();
    List<String> policyCalls = new CopyOnWriteArrayList<>();
    LoadErrorHandlingPolicy recordingPolicy =
        new DefaultLoadErrorHandlingPolicy() {
          @Override
          public int getMinimumLoadableRetryCount(int dataType) {
            policyThreads.add(Thread.currentThread());
            policyCalls.add("getMinimumLoadableRetryCount");
            return super.getMinimumLoadableRetryCount(dataType);
          }

          @Override
          public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
            policyThreads.add(Thread.currentThread());
            policyCalls.add("getRetryDelayMsFor");
            return 0;
          }

          @Override
          public void onLoadTaskConcluded(long loadTaskId) {
            policyThreads.add(Thread.currentThread());
            policyCalls.add("onLoadTaskConcluded");
          }
        };
    FakeExoMediaDrm.LicenseServer licenseServer =
        new FakeExoMediaDrm.LicenseServer.Builder()
            .addAllowedSchemeDatas(DRM_SCHEME_DATAS)
            .setFailedRequestCount(1)
            .build();
    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .setLoadErrorHandlingPolicy(recordingPolicy)
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    ShadowLooper mainLooper = shadowOf(Looper.getMainLooper());
    mainLooper.idle();

    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    while (mainLooper.isIdle()) {
      // Wait for the failed attempt to post its catchingAsync callback onto mainLooper.
    }
    drmSession.release(/* eventDispatcher= */ null);
    mainLooper.idle();

    assertThat(ImmutableSet.copyOf(policyThreads)).containsExactly(playbackThread);
    assertThat(policyCalls).containsExactly("onLoadTaskConcluded");
    drmSessionManager.release();
  }

  @Test
  public void
      deviceNotProvisioned_exceptionThrownFromOpenSession_provisioningDoneAndOpenSessionRetried() {
    deviceNotProvisionedExceptionThrownFromOpenSessionProvisioningDoneAndOpenSessionRetried(
        /* throwNoSuchMethodErrorForNotProvisioned= */ false);
  }

  /** Testing workarounds for b/291440132. */
  @Config(sdk = 34)
  @Test
  public void
      deviceNotProvisioned_exceptionThrownFromOpenSession_provisioningDoneAndOpenSessionRetried_noSuchMethodError() {
    deviceNotProvisionedExceptionThrownFromOpenSessionProvisioningDoneAndOpenSessionRetried(
        /* throwNoSuchMethodErrorForNotProvisioned= */ true);
  }

  private static void
      deviceNotProvisionedExceptionThrownFromOpenSessionProvisioningDoneAndOpenSessionRetried(
          boolean throwNoSuchMethodErrorForNotProvisioned) {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);

    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid ->
                    new FakeExoMediaDrm.Builder()
                        .setProvisionsRequired(1)
                        .throwNoSuchMethodErrorForProvisioningAndResourceBusy(
                            throwNoSuchMethodErrorForNotProvisioned)
                        .build())
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    // Confirm that opening the session threw NotProvisionedException (otherwise state would be
    // OPENED)
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENING);
    waitForOpenedWithKeys(drmSession);

    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    assertThat(drmSession.queryKeyStatus())
        .containsExactly(FakeExoMediaDrm.KEY_STATUS_KEY, FakeExoMediaDrm.KEY_STATUS_AVAILABLE);
    assertThat(licenseServer.getReceivedProvisionRequests()).hasSize(1);
  }

  @Test
  public void
      deviceNotProvisioned_exceptionThrownFromGetKeyRequest_provisioningDoneAndOpenSessionRetried() {
    deviceNotProvisionedExceptionThrownFromGetKeyRequestProvisioningDoneAndOpenSessionRetried(
        /* throwNoSuchMethodErrorForNotProvisioned= */ false);
  }

  /** Testing workarounds for b/291440132. */
  @Config(sdk = 34)
  @Test
  public void
      deviceNotProvisioned_exceptionThrownFromGetKeyRequest_provisioningDoneAndOpenSessionRetried_noSuchMethodError() {
    deviceNotProvisionedExceptionThrownFromGetKeyRequestProvisioningDoneAndOpenSessionRetried(
        /* throwNoSuchMethodErrorForNotProvisioned= */ true);
  }

  private static void
      deviceNotProvisionedExceptionThrownFromGetKeyRequestProvisioningDoneAndOpenSessionRetried(
          boolean throwNoSuchMethodErrorForNotProvisioned) {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);

    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid ->
                    new FakeExoMediaDrm.Builder()
                        .setProvisionsRequired(1)
                        .throwNotProvisionedExceptionFromGetKeyRequest()
                        .throwNoSuchMethodErrorForProvisioningAndResourceBusy(
                            throwNoSuchMethodErrorForNotProvisioned)
                        .build())
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED);
    waitForOpenedWithKeys(drmSession);

    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    assertThat(drmSession.queryKeyStatus())
        .containsExactly(FakeExoMediaDrm.KEY_STATUS_KEY, FakeExoMediaDrm.KEY_STATUS_AVAILABLE);
    assertThat(licenseServer.getReceivedProvisionRequests()).hasSize(1);
  }

  @Test
  public void deviceNotProvisioned_doubleProvisioningHandledAndOpenSessionRetried() {
    deviceNotProvisionedDoubleProvisioningHandledAndOpenSessionRetried(
        /* throwNoSuchMethodErrorForNotProvisioned= */ false);
  }

  /** Testing workarounds for b/291440132. */
  @Config(sdk = 34)
  @Test
  public void
      deviceNotProvisioned_doubleProvisioningHandledAndOpenSessionRetried_noSuchMethodError() {
    deviceNotProvisionedDoubleProvisioningHandledAndOpenSessionRetried(
        /* throwNoSuchMethodErrorForNotProvisioned= */ true);
  }

  private static void deviceNotProvisionedDoubleProvisioningHandledAndOpenSessionRetried(
      boolean throwNoSuchMethodErrorForNotProvisioned) {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);

    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid ->
                    new FakeExoMediaDrm.Builder()
                        .setProvisionsRequired(2)
                        .throwNoSuchMethodErrorForProvisioningAndResourceBusy(
                            throwNoSuchMethodErrorForNotProvisioned)
                        .build())
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    // Confirm that opening the session threw NotProvisionedException (otherwise state would be
    // OPENED)
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENING);
    waitForOpenedWithKeys(drmSession);

    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    assertThat(drmSession.queryKeyStatus())
        .containsExactly(FakeExoMediaDrm.KEY_STATUS_KEY, FakeExoMediaDrm.KEY_STATUS_AVAILABLE);
    assertThat(licenseServer.getReceivedProvisionRequests()).hasSize(2);
  }

  @Test
  public void keyResponseIndicatesProvisioningRequired_provisioningDone() {
    keyResponseIndicatesProvisioningRequiredProvisioningDone(
        /* throwNoSuchMethodErrorForNotProvisioned= */ false);
  }

  /** Testing workarounds for b/291440132. */
  @Config(sdk = 34)
  @Test
  public void keyResponseIndicatesProvisioningRequired_provisioningDone_noSuchMethodError() {
    keyResponseIndicatesProvisioningRequiredProvisioningDone(
        /* throwNoSuchMethodErrorForNotProvisioned= */ true);
  }

  private static void keyResponseIndicatesProvisioningRequiredProvisioningDone(
      boolean throwNoSuchMethodErrorForNotProvisioned) {
    FakeExoMediaDrm.LicenseServer licenseServer =
        new FakeExoMediaDrm.LicenseServer.Builder()
            .addAllowedSchemeDatas(DRM_SCHEME_DATAS)
            .setRequiresProvisioning(true)
            .build();

    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID,
                uuid ->
                    new FakeExoMediaDrm.Builder()
                        .throwNoSuchMethodErrorForProvisioningAndResourceBusy(
                            throwNoSuchMethodErrorForNotProvisioned)
                        .build())
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED);
    waitForOpenedWithKeys(drmSession);

    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENED_WITH_KEYS);
    assertThat(drmSession.queryKeyStatus())
        .containsExactly(FakeExoMediaDrm.KEY_STATUS_KEY, FakeExoMediaDrm.KEY_STATUS_AVAILABLE);
    assertThat(licenseServer.getReceivedProvisionRequests()).hasSize(1);
  }

  @Test
  public void provisioningUndoneWhileManagerIsActive_deviceReprovisioned() {
    provisioningUndoneWhileManagerIsActiveDeviceReprovisioned(
        /* throwNoSuchMethodErrorForNotProvisioned= */ false);
  }

  /** Testing workarounds for b/291440132. */
  @Config(sdk = 34)
  @Test
  public void provisioningUndoneWhileManagerIsActive_deviceReprovisioned_noSuchMethodError() {
    provisioningUndoneWhileManagerIsActiveDeviceReprovisioned(
        /* throwNoSuchMethodErrorForNotProvisioned= */ true);
  }

  private static void provisioningUndoneWhileManagerIsActiveDeviceReprovisioned(
      boolean throwNoSuchMethodErrorForNotProvisioned) {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);

    FakeExoMediaDrm mediaDrm =
        new FakeExoMediaDrm.Builder()
            .setProvisionsRequired(2)
            .throwNoSuchMethodErrorForProvisioningAndResourceBusy(
                throwNoSuchMethodErrorForNotProvisioned)
            .build();
    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(DRM_SCHEME_UUID, new AppManagedProvider(mediaDrm))
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .build(/* mediaDrmCallback= */ licenseServer);
    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    // Confirm that opening the session threw NotProvisionedException (otherwise state would be
    // OPENED)
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENING);
    waitForOpenedWithKeys(drmSession);
    drmSession.release(/* eventDispatcher= */ null);

    mediaDrm.resetProvisioning();

    drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    // Confirm that opening the session threw NotProvisionedException (otherwise state would be
    // OPENED)
    assertThat(drmSession.getState()).isEqualTo(DrmSession.STATE_OPENING);
    waitForOpenedWithKeys(drmSession);
    assertThat(licenseServer.getReceivedProvisionRequests()).hasSize(4);
  }

  @Test
  public void managerNotPrepared_acquireSessionAndPreacquireSessionFail() throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .build(/* mediaDrmCallback= */ licenseServer);

    assertThrows(
        Exception.class,
        () ->
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    assertThrows(
        Exception.class,
        () ->
            drmSessionManager.preacquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
  }

  @Test
  public void managerReleasing_acquireSessionAndPreacquireSessionFail() throws Exception {
    FakeExoMediaDrm.LicenseServer licenseServer =
        FakeExoMediaDrm.LicenseServer.allowingSchemeDatas(DRM_SCHEME_DATAS);
    DefaultDrmSessionManager drmSessionManager =
        new DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                DRM_SCHEME_UUID, uuid -> new FakeExoMediaDrm.Builder().build())
            .build(/* mediaDrmCallback= */ licenseServer);

    drmSessionManager.setPlayer(/* playbackLooper= */ Looper.myLooper(), PlayerId.UNSET);
    drmSessionManager.prepare();
    DrmSession drmSession =
        checkNotNull(
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    drmSessionManager.release();

    // The manager's prepareCount is now zero, but the drmSession is keeping it in a 'releasing'
    // state. acquireSession and preacquireSession should still fail.
    assertThrows(
        Exception.class,
        () ->
            drmSessionManager.acquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));
    assertThrows(
        Exception.class,
        () ->
            drmSessionManager.preacquireSession(
                /* eventDispatcher= */ null, FORMAT_WITH_DRM_INIT_DATA));

    drmSession.release(/* eventDispatcher= */ null);
  }

  private static void waitForOpenedWithKeys(DrmSession drmSession) {
    while (drmSession.getState() != DrmSession.STATE_OPENED_WITH_KEYS) {
      // Check the error first, so we get a meaningful failure if there's been an error.
      assertThat(drmSession.getError()).isNull();
      assertThat(drmSession.getState()).isAnyOf(DrmSession.STATE_OPENING, DrmSession.STATE_OPENED);
      // Allow the key response to be handled.
      ShadowLooper.idleMainLooper();
    }
  }
}
