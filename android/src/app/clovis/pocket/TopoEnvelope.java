package app.clovis.pocket;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Enveloppe RMS progressive (tranches de 70 ms, 0..1 stocké en octet) calculée directement sur l'audio du topo.
 * Java pur sans dépendance Android : testée par TopoEnvelopeCheck. Permet au sonogramme de réagir même quand
 * MediaPlayer utilise la sortie matérielle offloaded où Visualizer reste muet.
 */
final class TopoEnvelope {
    static final int STEP_MS = 70;
    static final int MAX_BUCKETS = 9000;
    static final double RMS_FLOOR_DB = -48.0;
    static final double RMS_CEIL_DB = -10.0;
    private static final int WAV_CHUNK_BYTES = 16384;

    private TopoEnvelope() {
    }

    static final class Builder {
        private volatile byte[] buckets = new byte[512];
        private volatile int count;
        private volatile boolean done;

        private double accSumSq;
        private long accSamples;
        private int configuredRate = 24000;
        private int configuredChannels = 1;
        private long targetSamplesPerBucket = Math.max(1L, (24000L * STEP_MS) / 1000L);

        void appendPcm16(byte[] pcm, int offset, int length, int sampleRate, int channels) {
            if (pcm == null || length <= 1 || count >= MAX_BUCKETS) {
                return;
            }
            int safeRate = Math.max(8000, sampleRate);
            int safeChannels = Math.max(1, channels);
            if (safeRate != configuredRate || safeChannels != configuredChannels) {
                configuredRate = safeRate;
                configuredChannels = safeChannels;
                long frames = Math.max(1L, (safeRate * (long) STEP_MS) / 1000L);
                targetSamplesPerBucket = frames * safeChannels;
            }
            int end = Math.min(pcm.length, offset + length);
            int frameBytes = 2 * safeChannels;
            int alignedEnd = offset + ((end - offset) / frameBytes) * frameBytes;
            for (int i = offset; i + 1 < alignedEnd; i += 2) {
                if (count >= MAX_BUCKETS) {
                    return;
                }
                int sample = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
                accSumSq += (double) sample * (double) sample;
                accSamples++;
                if (accSamples >= targetSamplesPerBucket) {
                    emitBucket();
                }
            }
        }

        void flush() {
            if (accSamples > 0 && count < MAX_BUCKETS) {
                emitBucket();
            }
            done = true;
        }

        boolean readyAtMs(int positionMs) {
            int n = count;
            if (n <= 0) {
                return false;
            }
            int idx = Math.max(0, positionMs / STEP_MS);
            return idx < n || done;
        }

        double levelAtMs(int positionMs) {
            int n = count;
            byte[] data = buckets;
            if (n <= 0 || data == null || data.length == 0) {
                return 0.0;
            }
            int idx = Math.max(0, Math.min(positionMs / STEP_MS, Math.min(n, data.length) - 1));
            return (data[idx] & 0xFF) / 255.0;
        }

        int bucketCount() {
            return count;
        }

        private void emitBucket() {
            double rms = accSamples > 0 ? Math.sqrt(accSumSq / accSamples) : 0.0;
            double db = rms <= 0.0 ? -120.0 : 20.0 * Math.log10(rms / 32768.0);
            double norm = LevelMeter.fromDb(db, RMS_FLOOR_DB, RMS_CEIL_DB);
            int quantized = (int) Math.round(Math.max(0.0, Math.min(1.0, norm)) * 255.0);
            accSumSq = 0.0;
            accSamples = 0;

            int idx = count;
            if (idx >= MAX_BUCKETS) {
                return;
            }
            byte[] arr = buckets;
            if (idx >= arr.length) {
                arr = Arrays.copyOf(arr, Math.min(MAX_BUCKETS, Math.max(arr.length * 2, idx + 64)));
                buckets = arr;
            }
            arr[idx] = (byte) (quantized & 0xFF);
            count = idx + 1;
        }
    }

    static boolean fillFromWav(File file, Builder builder, AtomicBoolean cancelled) {
        if (file == null || builder == null || !file.isFile()) {
            return false;
        }
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] riff = new byte[12];
            if (!readFully(in, riff, 12)) {
                return false;
            }
            if (!"RIFF".equals(new String(riff, 0, 4, StandardCharsets.US_ASCII))
                    || !"WAVE".equals(new String(riff, 8, 4, StandardCharsets.US_ASCII))) {
                return false;
            }
            int channels = 0;
            int sampleRate = 0;
            int bitsPerSample = 0;
            int audioFormat = 0;
            boolean hasFmt = false;
            byte[] hdr = new byte[8];
            while (readFully(in, hdr, 8)) {
                if (cancelled != null && cancelled.get()) {
                    return true;
                }
                String chunkId = new String(hdr, 0, 4, StandardCharsets.US_ASCII);
                long chunkSize = u32le(hdr, 4);
                if ("fmt ".equals(chunkId)) {
                    if (chunkSize < 16 || chunkSize > 65536) {
                        return false;
                    }
                    byte[] fmt = new byte[(int) chunkSize];
                    if (!readFully(in, fmt, (int) chunkSize)) {
                        return false;
                    }
                    audioFormat = u16le(fmt, 0);
                    channels = u16le(fmt, 2);
                    sampleRate = (int) u32le(fmt, 4);
                    bitsPerSample = u16le(fmt, 14);
                    if ((audioFormat != 1 && audioFormat != 0xFFFE) || bitsPerSample != 16
                            || channels < 1 || sampleRate < 8000) {
                        return false;
                    }
                    hasFmt = true;
                    if ((chunkSize & 1L) != 0L) {
                        skipFully(in, 1L);
                    }
                } else if ("data".equals(chunkId)) {
                    if (!hasFmt) {
                        return false;
                    }
                    long remaining = (chunkSize == 0L || chunkSize == 0xFFFFFFFFL) ? Long.MAX_VALUE : chunkSize;
                    byte[] buf = new byte[WAV_CHUNK_BYTES];
                    int frameBytes = 2 * channels;
                    int carryover = 0;
                    while (remaining > 0 && builder.bucketCount() < MAX_BUCKETS) {
                        if (cancelled != null && cancelled.get()) {
                            break;
                        }
                        int toRead = (int) Math.min((long) (buf.length - carryover), remaining);
                        int r = in.read(buf, carryover, toRead);
                        if (r <= 0) {
                            break;
                        }
                        if (remaining != Long.MAX_VALUE) {
                            remaining -= r;
                        }
                        int total = carryover + r;
                        int usable = (total / frameBytes) * frameBytes;
                        if (usable > 0) {
                            builder.appendPcm16(buf, 0, usable, sampleRate, channels);
                        }
                        carryover = total - usable;
                        if (carryover > 0) {
                            System.arraycopy(buf, usable, buf, 0, carryover);
                        }
                    }
                    builder.flush();
                    return true;
                } else {
                    long skip = chunkSize + (chunkSize & 1L);
                    if (!skipFully(in, skip)) {
                        break;
                    }
                }
            }
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean readFully(FileInputStream in, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r < 0) {
                return false;
            }
            off += r;
        }
        return true;
    }

    private static boolean skipFully(FileInputStream in, long bytes) throws IOException {
        long left = bytes;
        while (left > 0) {
            long skipped = in.skip(left);
            if (skipped > 0) {
                left -= skipped;
            } else {
                if (in.read() < 0) {
                    return false;
                }
                left--;
            }
        }
        return true;
    }

    private static int u16le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32le(byte[] b, int off) {
        return (b[off] & 0xFFL)
                | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }
}
