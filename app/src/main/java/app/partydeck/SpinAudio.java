package app.partydeck;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;

import java.io.IOException;
import java.nio.ByteBuffer;

/** The Sendspin output changes only its own AudioTrack gain, never Android or HDMI volume. */
final class SpinAudio {
    private final SpinBuffer buffer;
    private final AudioManager audio;
    private final Runnable onFatal;
    private final AudioAttributes attributes = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    private Focus focus;

    SpinAudio(Context context, Runnable onFatal) {
        audio = (AudioManager)context.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
        this.onFatal = onFatal;
        buffer = new SpinBuffer(new Device(), onFatal);
    }

    void format(int sampleRate, int channels) throws IOException {
        buffer.format(sampleRate, channels);
    }

    void pcm(byte[] data, int offset, int length, long localPresentationUs) throws IOException {
        buffer.pcm(data, offset, length, localPresentationUs);
    }

    void volume(int percent, boolean mute) { buffer.volume(percent, mute); }
    void clear() { buffer.clear(); }
    void clearFrom(long localPresentationUs) { buffer.clearFrom(localPresentationUs); }
    void stop() { buffer.stop(); }
    void close() { buffer.close(); }

    private final class Focus implements AudioManager.OnAudioFocusChangeListener {
        @Override public void onAudioFocusChange(int change) {
            if (change >= 0) return;
            synchronized (buffer) {
                if (focus != this) return;
                // Discard even on transient loss. Do not resurrect buffered party music
                // when focus is returned after another app or a system prompt.
                buffer.close();
            }
            onFatal.run();
        }
    }

    private static final class Focus26 {
        static Runnable request(AudioManager audio, AudioAttributes attributes, Focus listener) {
            AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener(listener).build();
            if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return null;
            return () -> audio.abandonAudioFocusRequest(request);
        }
    }

    /** All methods run under the same lock as stream transitions and focus loss. */
    private final class Device implements SpinBuffer.Output {
        private AudioTrack track;
        private Runnable abandon;

        @Override public void open(int rate, int channels) throws IOException {
            int mask = channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            int encoding = AudioFormat.ENCODING_PCM_16BIT;
            int min = AudioTrack.getMinBufferSize(rate, mask, encoding);
            if (min <= 0) throw new IOException("Unsupported Android audio format");
            int frames = Math.max(rate * 80 / 1000, (min + channels * 2 - 1) / (channels * 2));
            AudioFormat format = new AudioFormat.Builder().setSampleRate(rate)
                    .setChannelMask(mask).setEncoding(encoding).build();
            track = new AudioTrack(attributes, format, frames * channels * 2,
                    AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
            if (track.getState() != AudioTrack.STATE_INITIALIZED)
                throw new IOException("Could not open audio output");
        }

        @Override public void gain(float gain) throws IOException {
            if (track.setVolume(gain) != AudioTrack.SUCCESS)
                throw new IOException("Could not set player gain");
        }

        @SuppressWarnings("deprecation")
        @Override public void play() throws IOException {
            Focus listener = new Focus();
            focus = listener;
            if (Build.VERSION.SDK_INT >= 26) {
                abandon = Focus26.request(audio, attributes, listener);
            } else if (audio.requestAudioFocus(listener, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                abandon = () -> audio.abandonAudioFocus(listener);
            }
            if (abandon == null) throw new IOException("Audio focus unavailable");
            track.play();
        }

        @Override public void write(ByteBuffer bytes) throws IOException {
            if (track.write(bytes, bytes.remaining(), AudioTrack.WRITE_NON_BLOCKING) < 0)
                throw new IOException("Android audio write failed");
        }

        @Override public void release() {
            focus = null;
            if (track != null) {
                // stop() drains a streaming track. Pause + flush discards its tail immediately.
                try { track.pause(); } catch (RuntimeException ignored) {}
                try { track.flush(); } catch (RuntimeException ignored) {}
                try { track.release(); } catch (RuntimeException ignored) {}
                track = null;
            }
            if (abandon != null) {
                try { abandon.run(); } catch (RuntimeException ignored) {}
                abandon = null;
            }
        }
    }
}
