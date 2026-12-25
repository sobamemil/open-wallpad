package com.sobamemil.wallpad;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Calendar;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class TtsAudioManager {
    private static final String TAG = "TtsAudio";
    private static final String PRIMARY_ENGINE_ID = "tts.gemini_tts";
    private static final String FALLBACK_ENGINE_ID = "tts.edge_tts_service_edge_tts";
    private static final String TERTIARY_FALLBACK_ENGINE_ID = "tts.google_translate_en_com";
    private static final long DEDUP_MS = 30000L;
    static final float PLAYBACK_SPEED = 1.25f;

    private final AudioManager audioManager;
    private final Config config;
    private NativeElevatorSuppressor elevatorSuppressor;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Map<String, String> urlCache = new ConcurrentHashMap<>();
    private final Map<String, Long> lastSpokenAt = new ConcurrentHashMap<>();
    private final Object playerLock = new Object();
    private MediaPlayer activePlayer;
    private volatile boolean stopped = false;
    private volatile boolean callActive = false;

    private final AudioManager.OnAudioFocusChangeListener focusListener = new AudioManager.OnAudioFocusChangeListener() {
        @Override
        public void onAudioFocusChange(int focusChange) {
            // Transient announcement playback only.
        }
    };

    public TtsAudioManager(Context context, Config config) {
        this.audioManager = (AudioManager) context.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
        this.config = config;
    }

    public void setCallActive(boolean active) {
        this.callActive = active;
    }

    public void setElevatorSuppressor(NativeElevatorSuppressor suppressor) {
        this.elevatorSuppressor = suppressor;
    }

    public void stop() {
        stopped = true;
        releasePlayer();
        exec.shutdownNow();
    }

    public void speak(final String message, final boolean forceTest) {
        if (stopped || message == null || message.trim().isEmpty()) return;
        if (!forceTest) {
            if (!config.getVoiceAlertEnabled()) return;
            if (callActive) {
                Log.i(TAG, "Skipped TTS while door/lobby call active: " + message);
                return;
            }
            if (config.getVoiceQuietNight()) {
                int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
                if (hr < 8 || hr >= 22) {
                    Log.i(TAG, "Skipped TTS during quiet night hours: " + message);
                    return;
                }
            }
            Long prev = lastSpokenAt.get(message);
            long now = System.currentTimeMillis();
            if (prev != null && (now - prev) < DEDUP_MS) {
                return;
            }
            lastSpokenAt.put(message, now);
        }

        final String voice = config.getVoiceProfile();
        final String cacheKey = voice + "|" + message;
        exec.execute(new Runnable() {
            @Override
            public void run() {
                if (stopped) return;
                // Primary: Gemini TTS (Achird for male profile, null for default/HA integration config; no urlCache so voice changes apply immediately)
                String primaryUrl = fetchTtsUrl(PRIMARY_ENGINE_ID, message, "ko-KR", resolvePrimaryGeminiVoice(voice));
                boolean played = (primaryUrl != null && !primaryUrl.isEmpty()) && playAudioUrl(primaryUrl);
                if (!played && !stopped) {
                    // Secondary fallback: Edge TTS (with urlCache and voice profile)
                    String audioUrl = urlCache.get(cacheKey);
                    if (audioUrl == null) {
                        audioUrl = fetchTtsUrl(FALLBACK_ENGINE_ID, message, "ko-KR", voice);
                        if (audioUrl != null && !audioUrl.isEmpty()) {
                            urlCache.put(cacheKey, audioUrl);
                        }
                    }
                    played = (audioUrl != null && !audioUrl.isEmpty()) && playAudioUrl(audioUrl);
                    if (!played && !stopped) {
                        // Cached proxy URL may have expired; retry neural TTS once
                        urlCache.remove(cacheKey);
                        String freshUrl = fetchTtsUrl(FALLBACK_ENGINE_ID, message, "ko-KR", voice);
                        if (freshUrl != null && !freshUrl.isEmpty()) {
                            urlCache.put(cacheKey, freshUrl);
                            played = playAudioUrl(freshUrl);
                        }
                    }
                }
                if (!played && !stopped) {
                    // Tertiary fallback without overwriting neural cache entry
                    String fallbackUrl = fetchTtsUrl(TERTIARY_FALLBACK_ENGINE_ID, message, "ko", null);
                    if (fallbackUrl != null && !fallbackUrl.isEmpty()) {
                        playAudioUrl(fallbackUrl);
                    }
                }
            }
        });
    }

    static String resolvePrimaryGeminiVoice(String voiceProfile) {
        return "ko-KR-InJoonNeural".equals(voiceProfile) ? "Achird" : null;
    }

    static String buildTtsGetUrlPayload(String engineId, String message, String language, String voice) throws Exception {
        JSONObject body = new JSONObject();
        body.put("engine_id", engineId);
        body.put("message", message);
        body.put("language", language);
        if (voice != null && !voice.isEmpty()) {
            JSONObject opts = new JSONObject();
            opts.put("voice", voice);
            body.put("options", opts);
        }
        return body.toString();
    }

    private String fetchTtsUrl(String engineId, String message, String language, String voice) {
        if (!config.isHaConfigured() || !NetworkGuard.isAllowedUrl(config.haUrl)) {
            return null;
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL(config.haUrl.replaceAll("/+$", "") + "/api/tts_get_url");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Authorization", "Bearer " + config.haToken);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setDoOutput(true);

            byte[] payload = buildTtsGetUrlPayload(engineId, message, language, voice).getBytes("UTF-8");
            conn.setFixedLengthStreamingMode(payload.length);
            OutputStream os = conn.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();

            int code = conn.getResponseCode();
            if (code != 200) {
                Log.w(TAG, "tts_get_url(" + engineId + ") HTTP " + code);
                return null;
            }
            InputStream is = conn.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
            is.close();

            JSONObject resp = new JSONObject(baos.toString("UTF-8"));
            String resolved = resp.optString("url", "");
            if (resolved.isEmpty()) {
                String rel = resp.optString("path", "");
                if (!rel.isEmpty()) {
                    resolved = config.haUrl.replaceAll("/+$", "") + rel;
                }
            }
            return resolved;
        } catch (Exception e) {
            Log.w(TAG, "fetchTtsUrl(" + engineId + ") failed: " + e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private boolean playAudioUrl(String audioUrl) {
        final Object doneLock = new Object();
        final boolean[] finished = new boolean[]{false};
        final boolean[] hadError = new boolean[]{false};
        boolean focusGranted = false;
        MediaPlayer mp = null;
        try {
            releasePlayer();
            mp = new MediaPlayer();
            synchronized (playerLock) {
                activePlayer = mp;
            }
            // While native elevator audio streams are muted, keep app TTS audible on a separate stream.
            int streamType = (elevatorSuppressor != null && elevatorSuppressor.isActive())
                    ? AudioManager.STREAM_ALARM
                    : AudioManager.STREAM_MUSIC;
            mp.setAudioStreamType(streamType);
            mp.setDataSource(audioUrl);
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer p) {
                    synchronized (doneLock) {
                        finished[0] = true;
                        doneLock.notifyAll();
                    }
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer p, int what, int extra) {
                    synchronized (doneLock) {
                        hadError[0] = true;
                        finished[0] = true;
                        doneLock.notifyAll();
                    }
                    return true;
                }
            });
            mp.prepare();
            if (audioManager != null) {
                int focusRes = audioManager.requestAudioFocus(
                        focusListener,
                        streamType,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
                focusGranted = (focusRes == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
            }
            mp.start();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    mp.setPlaybackParams(new PlaybackParams()
                            .setSpeed(PLAYBACK_SPEED)
                            .setPitch(1.0f));
                } catch (Exception e) {
                    // Keep normal speed as a safe fallback if the device rejects playback params.
                    Log.w(TAG, "setPlaybackParams failed; using default speed: " + e.getMessage());
                }
            }
            synchronized (doneLock) {
                long deadline = System.currentTimeMillis() + 12000L;
                while (!finished[0] && !stopped && System.currentTimeMillis() < deadline) {
                    doneLock.wait(500L);
                }
            }
            return !hadError[0];
        } catch (Exception e) {
            Log.w(TAG, "playAudioUrl failed: " + e.getMessage());
            return false;
        } finally {
            releasePlayer();
            if (focusGranted && audioManager != null) {
                try {
                    audioManager.abandonAudioFocus(focusListener);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void releasePlayer() {
        synchronized (playerLock) {
            if (activePlayer != null) {
                try {
                    if (activePlayer.isPlaying()) activePlayer.stop();
                } catch (Exception ignored) {
                }
                try {
                    activePlayer.release();
                } catch (Exception ignored) {
                }
                activePlayer = null;
            }
        }
    }
}
