package com.eldertv.launcher;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 直播源音频响度增益（+8dB，带 tanh 软限幅）：
 * 央视等 IPTV 转发源音频平均响度实测约 -30dB，明显低于常规电视音量；
 * 在解码后的 PCM 上适度放大，并用 tanh 软限幅避免削波破音。
 * 对不支持的格式自动降级为不激活，任何异常都退化为静音，不影响播放稳定性。
 */
final class GainAudioProcessor implements AudioProcessor {
    private static final float GAIN = 2.5f; // +8 dB

    private AudioFormat format = AudioFormat.NOT_SET;
    private ByteBuffer output = EMPTY_BUFFER;
    private boolean ended;

    @Override
    public AudioFormat configure(AudioFormat inputAudioFormat) {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT
                && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            // 不支持的编码直接不激活，绝不抛异常中断音频管线
            format = AudioFormat.NOT_SET;
            return AudioFormat.NOT_SET;
        }
        format = inputAudioFormat;
        return inputAudioFormat;
    }

    @Override
    public boolean isActive() {
        return format != AudioFormat.NOT_SET;
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
        if (format == AudioFormat.NOT_SET || format.bytesPerFrame <= 0) {
            inputBuffer.position(inputBuffer.limit());
            return;
        }
        int position = inputBuffer.position();
        int limit = inputBuffer.limit();
        int frameBytes = format.bytesPerFrame;
        int bytes = ((limit - position) / frameBytes) * frameBytes;
        if (bytes <= 0) return;
        try {
            if (output.capacity() < bytes) {
                output = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
            } else {
                output.clear();
                output.order(ByteOrder.nativeOrder());
            }
            if (format.encoding == C.ENCODING_PCM_16BIT) {
                for (int i = 0; i < bytes; i += 2) {
                    float v = inputBuffer.getShort(position + i) / 32768f * GAIN;
                    output.putShort((short) Math.round(Math.tanh(v) * 32767f));
                }
            } else {
                for (int i = 0; i < bytes; i += 4) {
                    float v = inputBuffer.getFloat(position + i) * GAIN;
                    output.putFloat((float) Math.tanh(v));
                }
            }
            output.flip();
            inputBuffer.position(position + bytes);
        } catch (Throwable ignored) {
            // 任何意外都退化为静音输出，绝不向上抛出导致崩溃
            output = EMPTY_BUFFER;
            inputBuffer.position(limit);
        }
    }

    @Override
    public void queueEndOfStream() {
        ended = true;
    }

    @Override
    public ByteBuffer getOutput() {
        ByteBuffer result = output;
        output = EMPTY_BUFFER;
        return result;
    }

    @Override
    public boolean isEnded() {
        return ended && output == EMPTY_BUFFER;
    }

    @Override
    public void flush() {
        output = EMPTY_BUFFER;
        ended = false;
    }

    @Override
    public void reset() {
        format = AudioFormat.NOT_SET;
        flush();
    }
}
