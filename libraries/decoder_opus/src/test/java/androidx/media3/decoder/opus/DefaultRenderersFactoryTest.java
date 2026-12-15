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
package androidx.media3.decoder.opus;

import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.Comparator.comparing;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.Clock;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.test.utils.DefaultRenderersFactoryAsserts;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.shadows.MediaCodecInfoBuilder;

/** Unit test for {@link DefaultRenderersFactory} with {@link LibopusAudioRenderer} and Opus. */
@RunWith(AndroidJUnit4.class)
public final class DefaultRenderersFactoryTest {

  private static final Format OPUS_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_OPUS)
          .setChannelCount(2)
          .setSampleRate(48000)
          .build();

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Before
  public void setUp() {
    OpusLibrary.setAvailableForTesting(true);
  }

  @After
  public void tearDown() {
    OpusLibrary.resetForTesting();
  }

  @Test
  public void createRenderers_instantiatesOpusRenderer() {
    Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);

    DefaultRenderersFactoryAsserts.assertExtensionRendererCreated(
        LibopusAudioRenderer.class, C.TRACK_TYPE_AUDIO);
  }

  @Test
  public void createRenderers_unifiedDecoderRenderer_respectsExtensionRendererMode()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);

    DefaultRenderersFactoryAsserts.assertUnifiedExtensionDecoderPreference(
        LibopusAudioRenderer.class,
        C.TRACK_TYPE_AUDIO,
        OPUS_FORMAT,
        /* platformCodecName= */ "c2.android.opus.decoder",
        /* extensionCodecName= */ LibopusCodecInfo.NAME);
  }

  @Test
  public void createRenderers_customCryptoModePrefer_addsOpusAfterMediaCodecAudioRenderer() {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    OpusLibrary.setCryptoTypeForTesting(C.CRYPTO_TYPE_CUSTOM_BASE);
    DefaultRenderersFactory factory =
        new DefaultRenderersFactory(ApplicationProvider.getApplicationContext())
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);

    List<Class<?>> audioRendererClasses = createAudioRendererClasses(factory);

    assertThat(audioRendererClasses)
        .containsExactly(MediaCodecAudioRenderer.class, LibopusAudioRenderer.class)
        .inOrder();
  }

  @Test
  public void createRenderers_customCryptoModeOn_routesClearAndEncryptedOpus() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    OpusLibrary.setCryptoTypeForTesting(C.CRYPTO_TYPE_CUSTOM_BASE);
    Format customEncryptedOpusFormat =
        OPUS_FORMAT.buildUpon().setCryptoType(C.CRYPTO_TYPE_CUSTOM_BASE).build();
    DefaultRenderersFactory factory =
        new DefaultRenderersFactory(ApplicationProvider.getApplicationContext())
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
    List<Class<?>> audioRendererClasses = new ArrayList<>();
    int mediaCodecClearSupport;
    int mediaCodecEncryptedSupport;
    int libopusEncryptedSupport;

    Renderer[] renderers = createRenderers(factory);
    try {
      for (Renderer renderer : renderers) {
        if (renderer.getTrackType() == C.TRACK_TYPE_AUDIO) {
          audioRendererClasses.add(renderer.getClass());
          renderer.init(
              /* index= */ audioRendererClasses.size() - 1, PlayerId.UNSET, Clock.DEFAULT);
        }
      }
      MediaCodecAudioRenderer mediaCodecAudioRenderer =
          Iterables.getOnlyElement(
              Iterables.filter(Arrays.asList(renderers), MediaCodecAudioRenderer.class));
      LibopusAudioRenderer libopusAudioRenderer =
          Iterables.getOnlyElement(
              Iterables.filter(Arrays.asList(renderers), LibopusAudioRenderer.class));
      mediaCodecClearSupport =
          RendererCapabilities.getFormatSupport(
              mediaCodecAudioRenderer.supportsFormat(OPUS_FORMAT));
      mediaCodecEncryptedSupport =
          RendererCapabilities.getFormatSupport(
              mediaCodecAudioRenderer.supportsFormat(customEncryptedOpusFormat));
      libopusEncryptedSupport =
          RendererCapabilities.getFormatSupport(
              libopusAudioRenderer.supportsFormat(customEncryptedOpusFormat));
    } finally {
      for (Renderer renderer : renderers) {
        renderer.release();
      }
    }

    assertThat(audioRendererClasses)
        .containsExactly(MediaCodecAudioRenderer.class, LibopusAudioRenderer.class)
        .inOrder();
    assertThat(mediaCodecClearSupport).isEqualTo(C.FORMAT_HANDLED);
    assertThat(mediaCodecEncryptedSupport).isEqualTo(C.FORMAT_UNSUPPORTED_DRM);
    assertThat(libopusEncryptedSupport).isEqualTo(C.FORMAT_HANDLED);
  }

  @Test
  public void createRenderers_customCryptoModeOff_doesNotInstantiateOpusRenderer() {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    OpusLibrary.setCryptoTypeForTesting(C.CRYPTO_TYPE_CUSTOM_BASE);
    DefaultRenderersFactory factory =
        new DefaultRenderersFactory(ApplicationProvider.getApplicationContext())
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF);

    List<Class<?>> audioRendererClasses = createAudioRendererClasses(factory);

    assertThat(audioRendererClasses).containsExactly(MediaCodecAudioRenderer.class);
  }

  @Test
  public void createRenderers_frameworkCrypto_doesNotInstantiateOpusRenderer() {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    OpusLibrary.setCryptoTypeForTesting(C.CRYPTO_TYPE_FRAMEWORK);
    DefaultRenderersFactory factory =
        new DefaultRenderersFactory(ApplicationProvider.getApplicationContext())
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);

    List<Class<?>> audioRendererClasses = createAudioRendererClasses(factory);

    assertThat(audioRendererClasses).containsExactly(MediaCodecAudioRenderer.class);
  }

  @Test
  public void createRenderers_withUnifiedFlagDisabled_doesNotAddLibopusToMediaCodecAudioRenderer()
      throws Exception {
    Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    DefaultRenderersFactory factory =
        new DefaultRenderersFactory(ApplicationProvider.getApplicationContext())
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setMediaCodecSelector(
                (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> ImmutableList.of());
    int formatSupport;

    Renderer[] renderers = createRenderers(factory);
    try {
      MediaCodecAudioRenderer mediaCodecAudioRenderer =
          Iterables.getOnlyElement(
              Iterables.filter(Arrays.asList(renderers), MediaCodecAudioRenderer.class));
      mediaCodecAudioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
      formatSupport =
          RendererCapabilities.getFormatSupport(
              mediaCodecAudioRenderer.supportsFormat(OPUS_FORMAT));
    } finally {
      for (Renderer renderer : renderers) {
        renderer.release();
      }
    }

    assertThat(formatSupport).isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
  }

  @Test
  public void setExtensionAdapterFactory_forLibopus_usesRegisteredFactoryForDiscoveredExtension()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    Context context = ApplicationProvider.getApplicationContext();
    AtomicReference<MediaCodecAdapter.Configuration> receivedConfiguration =
        new AtomicReference<>();
    DefaultRenderersFactory factory =
        new DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setMediaCodecSelector(
                (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> ImmutableList.of())
            .setExtensionAdapterFactory(
                LibopusCodecInfo.NAME,
                configuration -> {
                  receivedConfiguration.set(configuration);
                  throw new IOException("Simulated custom factory invocation");
                });

    int unused = runMediaCodecAudioRenderer(factory, OPUS_FORMAT);

    assertThat(receivedConfiguration.get()).isNotNull();
    assertThat(receivedConfiguration.get().codecInfo.name).isEqualTo(LibopusCodecInfo.NAME);
  }

  @Test
  public void buildAudioRenderers_inprocSelectorModePrefer_keepsInprocAheadOfLibopus()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecInfo inprocOpus =
        createOpusCodecInfo(/* name= */ "c2.android.inproc.opus.decoder", /* capabilities= */ null);
    MediaCodecInfo systemOpus =
        createOpusCodecInfo(/* name= */ "c2.android.opus.decoder", /* capabilities= */ null);
    MediaCodecSelector inprocPrioritizingSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          List<MediaCodecInfo> decoders = new ArrayList<>();
          decoders.addAll(
              MediaCodecUtil.getExtensionDecoderInfos(
                  mimeType, requiresSecureDecoder, requiresTunnelingDecoder));
          decoders.add(systemOpus);
          decoders.add(inprocOpus);
          decoders.sort(
              comparing(
                  (MediaCodecInfo info) -> !info.name.equals("c2.android.inproc.opus.decoder")));
          return ImmutableList.copyOf(decoders);
        };
    List<String> attemptedCodecNames = new ArrayList<>();
    DefaultRenderersFactory factory =
        createCodecAttemptRecordingFactory(attemptedCodecNames)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setMediaCodecSelector(inprocPrioritizingSelector);

    int unused = runMediaCodecAudioRenderer(factory, OPUS_FORMAT);

    assertThat(attemptedCodecNames)
        .containsExactly(
            "c2.android.inproc.opus.decoder", LibopusCodecInfo.NAME, "c2.android.opus.decoder")
        .inOrder();
  }

  @Test
  public void supportsFormat_channelCountExceedsPlatform_reportsFallbackToLibopus()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecInfo eightChannelPlatformOpus = createEightChannelPlatformOpusCodecInfo();
    byte[] sixteenChannelHeader = new byte[37];
    System.arraycopy("OpusHead".getBytes(US_ASCII), 0, sixteenChannelHeader, 0, 8);
    sixteenChannelHeader[9] = 16;
    sixteenChannelHeader[18] = 1;
    // MP4 OpusSampleEntry specifies channelCount = 2 even when dOps carries 16 channels.
    Format sixteenChannelOpusFromHeader =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48000)
            .setInitializationData(ImmutableList.of(sixteenChannelHeader))
            .build();
    List<String> attemptedCodecNames = new ArrayList<>();
    DefaultRenderersFactory factory =
        createCodecAttemptRecordingFactory(attemptedCodecNames)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setMediaCodecSelector((mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
                ImmutableList.of(eightChannelPlatformOpus));

    int capabilities = runMediaCodecAudioRenderer(factory, sixteenChannelOpusFromHeader);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getDecoderSupport(capabilities))
        .isEqualTo(RendererCapabilities.DECODER_SUPPORT_FALLBACK);
    assertThat(attemptedCodecNames).containsExactly(LibopusCodecInfo.NAME);
  }

  private static DefaultRenderersFactory createCodecAttemptRecordingFactory(
      List<String> attemptedCodecNames) {
    return new DefaultRenderersFactory(ApplicationProvider.getApplicationContext()) {
      @Override
      protected MediaCodecAdapter.Factory getCodecAdapterFactory() {
        return configuration -> {
          attemptedCodecNames.add(configuration.codecInfo.name);
          throw new IOException("Simulated initialization failure");
        };
      }
    };
  }

  private static MediaCodecInfo createEightChannelPlatformOpusCodecInfo() {
    MediaFormat opus8ChMediaFormat =
        MediaFormat.createAudioFormat(MimeTypes.AUDIO_OPUS, /* sampleRate= */ 48000, 8);
    opus8ChMediaFormat.setString("max-channel-count", "8");
    opus8ChMediaFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096);
    CodecCapabilities eightChannelCapabilities =
        MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(opus8ChMediaFormat)
            .setProfileLevels(new CodecProfileLevel[0])
            .build();
    return createOpusCodecInfo(/* name= */ "c2.android.opus.decoder", eightChannelCapabilities);
  }

  private static MediaCodecInfo createOpusCodecInfo(
      String name, @Nullable CodecCapabilities capabilities) {
    return MediaCodecInfo.newInstance(
        name,
        MimeTypes.AUDIO_OPUS,
        MimeTypes.AUDIO_OPUS,
        capabilities,
        /* hardwareAccelerated= */ false,
        /* softwareOnly= */ true,
        /* vendor= */ false);
  }

  private static Renderer[] createRenderers(DefaultRenderersFactory factory) {
    return factory.createRenderers(
        new Handler(Looper.getMainLooper()),
        new VideoRendererEventListener() {},
        new AudioRendererEventListener() {},
        cueGroup -> {},
        metadata -> {});
  }

  private static int runMediaCodecAudioRenderer(DefaultRenderersFactory factory, Format format)
      throws Exception {
    Renderer[] renderers = createRenderers(factory);
    try {
      MediaCodecAudioRenderer audioRenderer =
          Iterables.getOnlyElement(
              Iterables.filter(Arrays.asList(renderers), MediaCodecAudioRenderer.class));
      try {
        audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
        int capabilities = audioRenderer.supportsFormat(format);
        FakeSampleStream sampleStream =
            new FakeSampleStream(
                new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
                /* mediaSourceEventDispatcher= */ null,
                DrmSessionManager.DRM_UNSUPPORTED,
                new DrmSessionEventListener.EventDispatcher(),
                /* initialFormat= */ format,
                ImmutableList.of(
                    FakeSampleStream.FakeSampleStreamItem.oneByteSample(
                        /* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                    FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM));
        sampleStream.writeData(/* startPositionUs= */ 0);
        audioRenderer.enable(
            RendererConfiguration.DEFAULT,
            new Format[] {format},
            sampleStream,
            /* positionUs= */ 0,
            /* joining= */ false,
            /* mayRenderStartOfStream= */ true,
            /* startPositionUs= */ 0,
            /* offsetUs= */ 0,
            /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
        try {
          audioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
        } catch (ExoPlaybackException ignored) {
          // Expected from simulated adapter initialization failure.
        }
        return capabilities;
      } finally {
        try {
          if (audioRenderer.getState() == Renderer.STATE_ENABLED) {
            audioRenderer.disable();
          }
        } finally {
          audioRenderer.reset();
        }
      }
    } finally {
      for (Renderer renderer : renderers) {
        renderer.release();
      }
      shadowOf(Looper.getMainLooper()).idle();
    }
  }

  private static List<Class<?>> createAudioRendererClasses(DefaultRenderersFactory factory) {
    List<Class<?>> audioRendererClasses = new ArrayList<>();
    Renderer[] renderers = createRenderers(factory);
    try {
      for (Renderer renderer : renderers) {
        if (renderer.getTrackType() == C.TRACK_TYPE_AUDIO) {
          audioRendererClasses.add(renderer.getClass());
        }
      }
    } finally {
      for (Renderer renderer : renderers) {
        renderer.release();
      }
    }
    return audioRendererClasses;
  }
}
