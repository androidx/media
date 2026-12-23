/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.transformer;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.ForwardingExtractor;
import androidx.media3.extractor.ForwardingExtractorOutput;
import androidx.media3.extractor.ForwardingExtractorsFactory;
import androidx.media3.extractor.ForwardingTrackOutput;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.mp4.Mp4Extractor;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Restricts encoded output when trimming an MP4 would expose frames past the clip end. */
/* package */ final class ClippingAssetLoaderListener implements AssetLoader.Listener {

  private final AssetLoader.Listener listener;
  private final MediaItem.ClippingConfiguration clip;
  // Written by the extractor on the loading thread and read by the selected video renderer.
  private final Set<String> tracksRequiringDecoding;

  public ClippingAssetLoaderListener(
      AssetLoader.Listener listener, MediaItem.ClippingConfiguration clip) {
    this.listener = listener;
    this.clip = clip;
    tracksRequiringDecoding = Collections.synchronizedSet(new HashSet<>());
  }

  /** Uses the sample table already parsed by the loader, without reopening the input. */
  public ExtractorsFactory wrapExtractorsFactory(ExtractorsFactory factory) {
    return new ForwardingExtractorsFactory(factory) {
      @Override
      public Extractor[] createExtractors() {
        return wrapMp4Extractors(super.createExtractors());
      }

      @Override
      public Extractor[] createExtractors(Uri uri, Map<String, List<String>> responseHeaders) {
        return wrapMp4Extractors(super.createExtractors(uri, responseHeaders));
      }
    };
  }

  @Override
  public void onDurationUs(long durationUs) {
    listener.onDurationUs(durationUs);
  }

  @Override
  public void onTrackCount(int trackCount) {
    listener.onTrackCount(trackCount);
  }

  @Override
  public boolean onTrackAdded(
      Format inputFormat, @AssetLoader.SupportedOutputTypes int supportedOutputTypes) {
    if (MimeTypes.isVideo(inputFormat.sampleMimeType)
        && inputFormat.id != null
        && tracksRequiringDecoding.contains(inputFormat.id)) {
      supportedOutputTypes = AssetLoader.SUPPORTED_OUTPUT_TYPE_DECODED;
    }
    return listener.onTrackAdded(inputFormat, supportedOutputTypes);
  }

  @Override
  public @Nullable SampleConsumer onOutputFormat(Format format) throws ExportException {
    return listener.onOutputFormat(format);
  }

  @Override
  public void onError(ExportException exportException) {
    listener.onError(exportException);
  }

  private Extractor[] wrapMp4Extractors(Extractor[] extractors) {
    for (int i = 0; i < extractors.length; i++) {
      if (extractors[i] instanceof Mp4Extractor) {
        Mp4Extractor extractor = (Mp4Extractor) extractors[i];
        extractors[i] =
            new ForwardingExtractor(extractor) {
              @Override
              public void init(ExtractorOutput output) {
                super.init(new ClippingExtractorOutput(output, extractor));
              }
            };
      }
    }
    return extractors;
  }

  private final class ClippingExtractorOutput extends ForwardingExtractorOutput {
    private final Mp4Extractor extractor;
    // The renderer sees the MP4 track ID in Format.id, not the index in the sample table.
    private final Map<String, Integer> videoTrackIndices;
    private boolean tracksEnded;

    public ClippingExtractorOutput(ExtractorOutput output, Mp4Extractor extractor) {
      super(output);
      this.extractor = extractor;
      videoTrackIndices = new HashMap<>();
    }

    @Override
    public TrackOutput track(int id, @C.TrackType int type) {
      TrackOutput output = super.track(id, type);
      if (type != C.TRACK_TYPE_VIDEO) {
        return output;
      }
      return new ForwardingTrackOutput(output) {
        @Override
        public void format(Format format) {
          if (format.id != null) {
            if (tracksEnded) {
              // Formats with chapter metadata may arrive after endTracks.
              checkClipEnd(format.id, id);
            } else {
              videoTrackIndices.put(format.id, id);
            }
          }
          super.format(format);
        }
      };
    }

    @Override
    public void endTracks() {
      // Mp4Extractor has populated its sample tables, but track selection hasn't started yet.
      tracksEnded = true;
      for (Map.Entry<String, Integer> track : videoTrackIndices.entrySet()) {
        checkClipEnd(track.getKey(), track.getValue());
      }
      super.endTracks();
    }

    private void checkClipEnd(String formatId, int trackIndex) {
      // Timestamps are in decode order. An excluded reference frame before a retained frame
      // cannot be dropped from the encoded stream. Decode it without rendering it instead.
      boolean sawExcludedFrame = false;
      for (long timeUs : extractor.getSampleTimestampsUs(trackIndex)) {
        if (timeUs >= clip.endPositionUs) {
          sawExcludedFrame = true;
        } else if (sawExcludedFrame && timeUs >= clip.startPositionUs) {
          tracksRequiringDecoding.add(formatId);
          return;
        }
      }
    }
  }
}
