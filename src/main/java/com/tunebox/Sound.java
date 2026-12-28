package com.tunebox;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.JavaLayerException;
import javazoom.jl.decoder.SampleBuffer;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

/** Turns a music file into sound, a small piece at a time. */
interface Sound extends AutoCloseable {
    int rate();

    int channels();

    long length();

    /** Where we are, in ms. */
    long position();

    void seek(long ms) throws Exception;

    /** The next piece (left, right, left, right...), or null at the end. */
    short[] read() throws Exception;

    @Override
    void close();

    int MAX_BYTES = 300_000_000;

    static Sound open(Path file) throws Exception {
        if (Files.size(file) > MAX_BYTES) throw new IOException("This file is too big");
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".mp3") ? new Mp3(file) : name.endsWith(".ogg") ? new Ogg(file) : new Wav(file);
    }

    // ------------------------------------------------------------------ mp3

    final class Mp3 implements Sound {
        private static final int[] BITS_1 = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0}, BITS_2 = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0};
        private static final int[] RATES = {44100, 48000, 32000};

        private final byte[] data;
        private final int rate, channels, samples;
        /** Where every small piece of the file begins. So we know the length, and can jump. */
        private int[] frames = new int[8192];
        private int count, now;
        private Bitstream stream;
        private Decoder decoder;

        Mp3(Path file) throws IOException {
            this.data = Files.readAllBytes(file);
            int at = Songs.readTag(file).start(), first = -1;
            while (at + 4 <= this.data.length) {
                int length = this.frameLength(at);
                if (length > 0 && (this.count > 0 || at + length + 4 <= this.data.length && this.frameLength(at + length) > 0)) {
                    if (first < 0) first = at;
                    if (this.count == this.frames.length) this.frames = Arrays.copyOf(this.frames, this.count * 2);
                    this.frames[this.count++] = at;
                    at += length;
                } else {
                    at++;
                }
            }
            if (first < 0) throw new IOException("This is no mp3");
            int version = this.data[first + 1] >> 3 & 3;
            this.rate = RATES[this.data[first + 2] >> 2 & 3] >> (version == 3 ? 0 : version == 2 ? 1 : 2);
            this.channels = (this.data[first + 3] & 0xC0) == 0xC0 ? 1 : 2;
            this.samples = version == 3 ? 1152 : 576;
            this.start(0);
        }

        /** 0 when no mp3 frame begins here. */
        private int frameLength(int at) {
            int b = this.data[at + 1], c = this.data[at + 2] & 0xFF;
            if (this.data[at] != (byte) 0xFF || (b & 0xE0) != 0xE0) return 0;
            int version = b >> 3 & 3, layer = b >> 1 & 3, bits = c >> 4, rate = c >> 2 & 3;
            if (version == 1 || layer != 1 || rate == 3 || bits == 0 || bits == 15) return 0;
            int hz = RATES[rate] >> (version == 3 ? 0 : version == 2 ? 1 : 2);
            return (version == 3 ? 144 * BITS_1[bits] : 72 * BITS_2[bits]) * 1000 / hz + (c >> 1 & 1);
        }

        private void start(int frame) {
            this.now = Math.clamp(frame, 0, this.count - 1);
            int from = this.frames[this.now];
            this.stream = new Bitstream(new ByteArrayInputStream(this.data, from, this.data.length - from));
            this.decoder = new Decoder();
        }

        @Override
        public int rate() { return this.rate; }

        @Override
        public int channels() { return this.channels; }

        @Override
        public long length() { return (long) this.count * this.samples * 1000 / this.rate; }

        @Override
        public long position() { return (long) this.now * this.samples * 1000 / this.rate; }

        @Override
        public void seek(long ms) throws Exception {
            int frame = (int) (ms * this.rate / 1000 / this.samples);
            this.start(frame - 3); // a frame can need something from the ones before it
            while (this.now < frame && this.read() != null) { }
        }

        @Override
        public short[] read() throws Exception {
            while (true) {
                Header header;
                try {
                    header = this.stream.readFrame();
                } catch (JavaLayerException e) { // something strange in the file: go on after it
                    if (++this.now >= this.count) return null;
                    this.start(this.now);
                    continue;
                }
                if (header == null || this.now >= this.count) return null;
                this.now++;
                try {
                    SampleBuffer out = (SampleBuffer) this.decoder.decodeFrame(header, this.stream);
                    return Arrays.copyOf(out.getBuffer(), out.getBufferLength());
                } catch (JavaLayerException | RuntimeException e) {
                    Tunebox.LOGGER.debug("A broken piece in the mp3", e);
                } finally {
                    this.stream.closeFrame();
                }
            }
        }

        @Override
        public void close() { }
    }

    // ------------------------------------------------------------------ ogg

    final class Ogg implements Sound {
        private final ByteBuffer data;
        private final ShortBuffer piece;
        private final long handle;
        private final int rate, channels;
        private final long length;
        private long now;
        private boolean closed;

        Ogg(Path file) throws IOException {
            byte[] bytes = Files.readAllBytes(file);
            this.data = MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                this.handle = STBVorbis.stb_vorbis_open_memory(this.data, stack.mallocInt(1), null);
                if (this.handle == 0L) {
                    MemoryUtil.memFree(this.data);
                    throw new IOException("This is no ogg music");
                }
                STBVorbisInfo info = STBVorbis.stb_vorbis_get_info(this.handle, STBVorbisInfo.malloc(stack));
                this.rate = info.sample_rate();
                this.channels = Math.min(2, info.channels());
            }
            this.length = Integer.toUnsignedLong(STBVorbis.stb_vorbis_stream_length_in_samples(this.handle));
            this.piece = MemoryUtil.memAllocShort(2048 * this.channels);
        }

        @Override
        public int rate() { return this.rate; }

        @Override
        public int channels() { return this.channels; }

        @Override
        public long length() { return this.length * 1000 / this.rate; }

        @Override
        public long position() { return this.now * 1000 / this.rate; }

        @Override
        public void seek(long ms) {
            this.now = Math.clamp(ms * this.rate / 1000, 0, Math.max(0, this.length - 1));
            STBVorbis.stb_vorbis_seek(this.handle, (int) this.now);
        }

        @Override
        public short[] read() {
            this.piece.clear();
            int n = STBVorbis.stb_vorbis_get_samples_short_interleaved(this.handle, this.channels, this.piece);
            if (n <= 0) return null;
            this.now += n;
            short[] out = new short[n * this.channels];
            this.piece.get(0, out);
            return out;
        }

        @Override
        public void close() {
            if (this.closed) return;
            this.closed = true;
            STBVorbis.stb_vorbis_close(this.handle);
            MemoryUtil.memFree(this.data);
            MemoryUtil.memFree(this.piece);
        }
    }

    // ------------------------------------------------------------------ wav

    final class Wav implements Sound {
        private final Path file;
        private AudioInputStream in;
        private AudioFormat format;
        private final long length;
        private long now;

        Wav(Path file) throws Exception {
            this.file = file;
            this.start();
            this.length = this.in.getFrameLength();
        }

        private void start() throws Exception {
            this.close();
            AudioInputStream raw = AudioSystem.getAudioInputStream(this.file.toFile());
            AudioFormat f = raw.getFormat();
            this.format = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, f.getSampleRate(), 16, f.getChannels(), f.getChannels() * 2, f.getSampleRate(), false);
            this.in = AudioSystem.getAudioInputStream(this.format, raw);
            this.now = 0;
        }

        @Override
        public int rate() { return (int) this.format.getSampleRate(); }

        @Override
        public int channels() { return this.format.getChannels(); }

        @Override
        public long length() { return Math.max(0, this.length) * 1000 / this.rate(); }

        @Override
        public long position() { return this.now * 1000 / this.rate(); }

        @Override
        public void seek(long ms) throws Exception {
            this.start();
            long bytes = ms * this.rate() / 1000 * this.format.getFrameSize(), left = bytes;
            while (left > 0) {
                long n = this.in.skip(left);
                if (n <= 0) break;
                left -= n;
            }
            this.now = (bytes - left) / this.format.getFrameSize();
        }

        @Override
        public short[] read() throws IOException {
            byte[] b = this.in.readNBytes(2048 * this.format.getFrameSize());
            int n = b.length / this.format.getFrameSize();
            if (n == 0) return null;
            this.now += n;
            short[] out = new short[n * this.format.getChannels()];
            for (int i = 0; i < out.length; i++) out[i] = (short) (b[i * 2] & 0xFF | b[i * 2 + 1] << 8);
            return out;
        }

        @Override
        public void close() {
            try {
                if (this.in != null) this.in.close();
            } catch (IOException ignored) { }
        }
    }
}
