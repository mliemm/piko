/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.crimera.downloader;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.view.Surface;

import app.morphe.extension.crimera.internal.media3.common.C;
import app.morphe.extension.crimera.internal.media3.common.util.MediaFormatUtil;
import app.morphe.extension.crimera.internal.media3.common.util.UnstableApi;
import app.morphe.extension.crimera.internal.media3.muxer.BufferInfo;
import app.morphe.extension.crimera.internal.media3.muxer.FileOutputStreamSeekableMuxerOutput;
import app.morphe.extension.crimera.internal.media3.muxer.Mp4Muxer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Re-encodes the video track of an MP4 as H.264 with the platform codecs, the decoder drawing
 * straight into the encoder's input surface. Use {@link #transcode} on a worker thread.
 */
@UnstableApi
final class H264Transcoder {
    private static final long TIMEOUT_US = 10_000;
    // A stuck codec must end in the original file being kept, not in a download that never finishes.
    private static final long STALL_LIMIT_NS = 10_000_000_000L;
    // About 6 Mbps at 1080p, enough that the second encode does not show.
    private static final int BITS_PER_PIXEL_SECOND = 3;

    private H264Transcoder() {
    }

    /**
     * Writes the video track of {@code input} to {@code output} as a video-only H.264 MP4.
     * Returns false, leaving {@code output} untouched, when there is no video in another codec.
     */
    static boolean transcode(File input, File output) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        MediaCodec encoder = null;
        Surface surface = null;
        try {
            extractor.setDataSource(input.getAbsolutePath());
            int track = findForeignVideoTrack(extractor);
            if (track < 0) return false;
            extractor.selectTrack(track);
            MediaFormat source = extractor.getTrackFormat(track);
            int width = source.getInteger(MediaFormat.KEY_WIDTH);
            int height = source.getInteger(MediaFormat.KEY_HEIGHT);

            MediaFormat target = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            target.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            target.setInteger(MediaFormat.KEY_BIT_RATE, width * height * BITS_PER_PIXEL_SECOND);
            // A hint for rate control; the real timing comes from each frame's timestamp.
            target.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            target.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.configure(target, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = encoder.createInputSurface();
            encoder.start();

            // Every frame has to reach the encoder, however slow it is. Ignored before Android 12.
            source.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0);
            decoder = MediaCodec.createDecoderByType(source.getString(MediaFormat.KEY_MIME));
            decoder.configure(source, surface, null, 0);
            decoder.start();

            try (FileOutputStream stream = new FileOutputStream(output);
                 Mp4Muxer muxer = new Mp4Muxer.Builder(new FileOutputStreamSeekableMuxerOutput(stream))
                         .setAttemptStreamableOutputEnabled(false)
                         .build()) {
                copy(extractor, decoder, encoder, muxer);
            }
            return true;
        } finally {
            if (decoder != null) decoder.release();
            if (surface != null) surface.release();
            if (encoder != null) encoder.release();
            extractor.release();
        }
    }

    private static int findForeignVideoTrack(MediaExtractor extractor) {
        for (int track = 0; track < extractor.getTrackCount(); track++) {
            String mime = extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("video/") && !MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime)) {
                return track;
            }
        }
        return -1;
    }

    /** True when {@code input} already holds an H.264 video track, which needs no conversion. */
    static boolean isH264(File input) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(input.getAbsolutePath());
            for (int track = 0; track < extractor.getTrackCount(); track++) {
                String mime = extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME);
                if (MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime)) return true;
            }
            return false;
        } finally {
            extractor.release();
        }
    }

    private static void copy(MediaExtractor extractor, MediaCodec decoder, MediaCodec encoder, Mp4Muxer muxer)
            throws Exception {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputEnd = false;
        boolean decoderEnd = false;
        int outputTrack = -1;
        long lastProgress = System.nanoTime();
        while (true) {
            if (!inputEnd) {
                int index = decoder.dequeueInputBuffer(0);
                if (index >= 0) {
                    int size = extractor.readSampleData(decoder.getInputBuffer(index), 0);
                    inputEnd = size < 0;
                    decoder.queueInputBuffer(index, 0, Math.max(size, 0), inputEnd ? 0 : extractor.getSampleTime(),
                            inputEnd ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    extractor.advance();
                    lastProgress = System.nanoTime();
                }
            }
            if (!decoderEnd) {
                int index = decoder.dequeueOutputBuffer(info, TIMEOUT_US);
                if (index >= 0) {
                    decoderEnd = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    // Rendering draws the frame into the encoder, stamped with its own time. A
                    // decoder writing to a surface reports no size for any frame, so every
                    // output buffer has to be drawn.
                    decoder.releaseOutputBuffer(index, true);
                    if (decoderEnd) encoder.signalEndOfInputStream();
                    lastProgress = System.nanoTime();
                }
            }
            int index = encoder.dequeueOutputBuffer(info, decoderEnd ? TIMEOUT_US : 0);
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                outputTrack = muxer.addTrack(MediaFormatUtil.createFormatFromMediaFormat(encoder.getOutputFormat()));
            } else if (index >= 0) {
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    ByteBuffer sample = encoder.getOutputBuffer(index);
                    sample.position(info.offset).limit(info.offset + info.size);
                    int flags = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 ? C.BUFFER_FLAG_KEY_FRAME : 0;
                    muxer.writeSampleData(outputTrack, sample,
                            new BufferInfo(info.presentationTimeUs, info.size, flags));
                }
                encoder.releaseOutputBuffer(index, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
                lastProgress = System.nanoTime();
            }
            if (System.nanoTime() - lastProgress > STALL_LIMIT_NS) throw new IOException("Video conversion stalled");
        }
    }
}
