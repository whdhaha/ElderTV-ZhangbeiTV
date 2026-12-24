package com.eldertv.launcher;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;

/**
 * 首页适老化语音提示：播放内置的欢迎语音 MP3。
 * 不依赖电视/盒子的系统 TTS 引擎（很多安卓电视没有中文语音库），
 * 使用与电视音量一致的媒体音量，所有异常静默忽略，绝不影响首页与播放。
 */
public class VoicePrompt {
    private final Context context;
    private MediaPlayer player;
    private long lastPlayedAt = 0L;

    public VoicePrompt(Context context) {
        this.context = context.getApplicationContext();
    }

    /** 距上次播报超过 minGapMs 才播，避免刚从频道返回首页时重复念 */
    public synchronized void playIfElapsed(long minGapMs) {
        long now = System.currentTimeMillis();
        if (now - lastPlayedAt < minGapMs) return;
        playInternal(now);
    }

    public synchronized void play() {
        playInternal(System.currentTimeMillis());
    }

    private void playInternal(long now) {
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.getStreamVolume(AudioManager.STREAM_MUSIC) <= 0) {
                // 电视处于静音时记下时间，不反复尝试
                lastPlayedAt = now;
                return;
            }
            releasePlayer();
            MediaPlayer mp = MediaPlayer.create(context, R.raw.voice_welcome);
            if (mp == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build());
            } else {
                mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            }
            mp.setOnCompletionListener(a -> releasePlayer());
            mp.setOnErrorListener((m, what, extra) -> {
                releasePlayer();
                return true;
            });
            mp.start();
            player = mp;
            lastPlayedAt = now;
        } catch (Throwable ignored) {
            releasePlayer();
        }
    }

    public synchronized void stop() {
        releasePlayer();
    }

    private void releasePlayer() {
        if (player == null) return;
        try {
            if (player.isPlaying()) player.stop();
        } catch (Throwable ignored) {
        }
        try {
            player.release();
        } catch (Throwable ignored) {
        }
        player = null;
    }
}
