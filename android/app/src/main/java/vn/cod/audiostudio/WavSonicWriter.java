package vn.cod.audiostudio;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;

import sonic.Sonic;

/**
 * Nhận PCM 16-bit stereo ở srcRate, đổi tốc độ / cao độ bằng Sonic, ghi WAV 44.1 kHz stereo 16-bit.
 * Cao độ đổi bằng resample (rate), tốc độ bù bằng speed:
 *   rate  = 2^(pitch/12) * srcRate / 44100
 *   speed = speedFactor / 2^(pitch/12)
 * → 2× / +12 ở 44.1 kHz là resample thuần (giống bản Windows).
 */
public final class WavSonicWriter {
    public static final int OUT_RATE = 44100;
    private final File file;
    private final OutputStream out;
    private final Sonic sonic;
    private final short[] buf = new short[8192 * 2];
    private final byte[] bytes = new byte[8192 * 4];
    private long dataBytes = 0;

    public WavSonicWriter(File file, int srcRate, float speedFactor, int pitchSemitones) throws IOException {
        this.file = file;
        this.out = new BufferedOutputStream(new FileOutputStream(file), 1 << 16);
        this.out.write(new byte[44]); // chỗ cho header, ghi lại khi xong
        double r = Math.pow(2.0, pitchSemitones / 12.0);
        this.sonic = new Sonic(srcRate, 2);
        this.sonic.setRate((float) (r * srcRate / OUT_RATE));
        this.sonic.setSpeed((float) (speedFactor / r));
        this.sonic.setPitch(1.0f);
        this.sonic.setQuality(1);
    }

    /** interleaved stereo, frames = số khung (mỗi khung 2 mẫu) */
    public void write(short[] stereo, int frames) throws IOException {
        if (frames <= 0) return;
        sonic.writeShortToStream(stereo, frames);
        drain();
    }

    private void drain() throws IOException {
        int n;
        while ((n = sonic.readShortFromStream(buf, buf.length / 2)) > 0) {
            int samples = n * 2;
            for (int i = 0; i < samples; i++) {
                short s = buf[i];
                bytes[i * 2] = (byte) (s & 0xff);
                bytes[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
            }
            out.write(bytes, 0, samples * 2);
            dataBytes += samples * 2L;
        }
    }

    public void finish() throws IOException {
        sonic.flushStream();
        drain();
        out.close();
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            raf.seek(0);
            raf.write(header(dataBytes));
        }
    }

    public void abort() {
        try { out.close(); } catch (IOException ignored) {}
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static byte[] header(long dataLen) {
        int channels = 2, bits = 16;
        int byteRate = OUT_RATE * channels * bits / 8;
        byte[] h = new byte[44];
        put(h, 0, "RIFF"); le32(h, 4, (int) (36 + dataLen)); put(h, 8, "WAVE");
        put(h, 12, "fmt "); le32(h, 16, 16); le16(h, 20, 1); le16(h, 22, channels);
        le32(h, 24, OUT_RATE); le32(h, 28, byteRate); le16(h, 32, channels * bits / 8); le16(h, 34, bits);
        put(h, 36, "data"); le32(h, 40, (int) dataLen);
        return h;
    }
    private static void put(byte[] b, int o, String s) { for (int i = 0; i < 4; i++) b[o + i] = (byte) s.charAt(i); }
    private static void le32(byte[] b, int o, int v) { for (int i = 0; i < 4; i++) b[o + i] = (byte) (v >> (8 * i)); }
    private static void le16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
}
