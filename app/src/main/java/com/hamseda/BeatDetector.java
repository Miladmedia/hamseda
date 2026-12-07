package com.hamseda;

/**
 * آشکارساز ریتم و ضرب‌آهنگ در زمان واقعی روی بافر PCM 16-bit
 */
public class BeatDetector {
    private float avgEnergy = 400f;
    private long lastBeatTimeMs = 0;
    private float sensitivity = 0.65f; // 0.1 (کم) تا 1.0 (زیاد)

    public static class Result {
        public final boolean isBeat;
        public final float normalizedLevel; // 0..1

        public Result(boolean isBeat, float normalizedLevel) {
            this.isBeat = isBeat;
            this.normalizedLevel = normalizedLevel;
        }
    }

    public void setSensitivity(float sensitivity) {
        this.sensitivity = Math.max(0.1f, Math.min(1.0f, sensitivity));
    }

    public float getSensitivity() {
        return sensitivity;
    }

    public Result process(byte[] pcm, int length) {
        if (pcm == null || length < 4) {
            return new Result(false, 0f);
        }

        double sumSq = 0;
        int sampleCount = length / 2;
        for (int i = 0; i < length - 1; i += 2) {
            short sample = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            sumSq += (double) sample * sample;
        }

        float rms = (float) Math.sqrt(sumSq / Math.max(1, sampleCount));
        float level = Math.min(1.0f, rms / 9000f);

        // آستانه پویا بر اساس حساسیت کاربر
        float multiplier = 2.15f - (sensitivity * 0.95f); // از ~1.2 تا ~2.05
        long now = System.currentTimeMillis();
        boolean isBeat = false;

        if (rms > 350f && rms > avgEnergy * multiplier && (now - lastBeatTimeMs) > 105) {
            isBeat = true;
            lastBeatTimeMs = now;
        }

        // میانگین متحرک نمایی برای تطبیق با ولوم آهنگ
        avgEnergy = avgEnergy * 0.88f + rms * 0.12f;
        if (avgEnergy < 220f) avgEnergy = 220f;

        return new Result(isBeat, level);
    }
}
