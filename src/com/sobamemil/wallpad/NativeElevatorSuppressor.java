package com.sobamemil.wallpad;

import android.content.Context;
import android.media.AudioManager;
import android.util.Log;

/**
 * Best-effort suppression of the native Commax elevator arrival audio while a call is active.
 *
 * The Commax elevator app plays its arrival sound either through a SoundPool using usage 5
 * (STREAM_NOTIFICATION) or by delegating to VoiceGuideService, whose MediaPlayer uses the
 * default STREAM_MUSIC route. Both streams are muted for the duration of a tracked call and
 * restored to their previous mute state afterwards. App TTS temporarily routes to STREAM_ALARM
 * while suppression is active so our own arrival announcement stays audible.
 */
public class NativeElevatorSuppressor {
    private static final String TAG = "ElevatorSuppress";
    private static final int[] STREAMS = new int[]{
            AudioManager.STREAM_NOTIFICATION,
            AudioManager.STREAM_MUSIC
    };

    private final AudioManager audioManager;
    private final boolean[] wasMuted = new boolean[STREAMS.length];
    private boolean active = false;

    public NativeElevatorSuppressor(Context context) {
        AudioManager am = null;
        try {
            am = (AudioManager) context.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
        } catch (Exception e) {
            Log.w(TAG, "AudioManager unavailable: " + e.getMessage());
        }
        this.audioManager = am;
    }

    public synchronized boolean isActive() {
        return active;
    }

    public synchronized void begin() {
        if (active || audioManager == null) return;
        int processed = 0;
        try {
            for (int i = 0; i < STREAMS.length; i++) {
                int stream = STREAMS[i];
                boolean previous = audioManager.isStreamMute(stream);
                wasMuted[i] = previous;
                processed = i + 1;
                if (!previous) {
                    audioManager.setStreamMute(stream, true);
                }
            }
            active = true;
            Log.i(TAG, "Native elevator audio suppression ON");
        } catch (Exception e) {
            // Undo only the streams we actually touched before the failure.
            for (int i = 0; i < processed; i++) {
                if (!wasMuted[i]) {
                    try {
                        audioManager.setStreamMute(STREAMS[i], false);
                    } catch (Exception ignored) {
                    }
                }
            }
            active = false;
            Log.w(TAG, "Native elevator audio suppression failed: " + e.getMessage());
        }
    }

    public synchronized void end() {
        if (!active) return;
        active = false;
        if (audioManager == null) return;
        for (int i = 0; i < STREAMS.length; i++) {
            if (!wasMuted[i]) {
                try {
                    audioManager.setStreamMute(STREAMS[i], false);
                } catch (Exception e) {
                    Log.w(TAG, "Failed to restore stream " + STREAMS[i] + ": " + e.getMessage());
                }
            }
        }
        Log.i(TAG, "Native elevator audio suppression OFF");
    }
}
