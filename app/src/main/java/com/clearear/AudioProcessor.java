package com.clearear;

final class AudioProcessor {
    private static final double LIMIT = 0.25;
    private final int sampleRate;
    private final Biquad highPass = new Biquad();
    private final Biquad low = new Biquad();
    private final Biquad mid = new Biquad();
    private final Biquad high = new Biquad();
    private double envelope;
    private double gain = 1;

    AudioProcessor(int sampleRate) {
        this.sampleRate = sampleRate;
        highPass.highPass(sampleRate, 100);
        configure(0, 0, 6, 0);
    }

    void configure(float lowDb, float midDb, float highDb, float gainDb) {
        low.peak(sampleRate, 250, lowDb);
        mid.peak(sampleRate, 1000, midDb);
        high.peak(sampleRate, 4000, highDb);
        gain = Math.pow(10, gainDb / 20.0);
    }

    void process(short[] samples, int length) {
        double attack = Math.exp(-1.0 / (0.005 * sampleRate));
        double release = Math.exp(-1.0 / (0.15 * sampleRate));
        for (int i = 0; i < length; i++) {
            double value = high.process(mid.process(low.process(
                    highPass.process(samples[i] / 32768.0)))) * gain;
            double magnitude = Math.abs(value);
            double smoothing = magnitude > envelope ? attack : release;
            envelope = smoothing * envelope + (1 - smoothing) * magnitude;
            if (envelope > 0.12) {
                double compressed = 0.12 * Math.pow(envelope / 0.12, 0.25);
                value *= compressed / envelope;
            }
            value = Math.max(-LIMIT, Math.min(LIMIT, value));
            samples[i] = (short) Math.round(value * 32767);
        }
    }

    private static final class Biquad {
        private double b0, b1, b2, a1, a2, x1, x2, y1, y2;

        void highPass(int rate, double frequency) {
            double omega = 2 * Math.PI * frequency / rate;
            double cosine = Math.cos(omega);
            double alpha = Math.sin(omega) / (2 * Math.sqrt(0.5));
            set((1 + cosine) / 2, -(1 + cosine), (1 + cosine) / 2,
                    1 + alpha, -2 * cosine, 1 - alpha);
        }

        void peak(int rate, double frequency, double db) {
            double omega = 2 * Math.PI * frequency / rate;
            double alpha = Math.sin(omega) / 2;
            double amplitude = Math.pow(10, db / 40);
            set(1 + alpha * amplitude, -2 * Math.cos(omega), 1 - alpha * amplitude,
                    1 + alpha / amplitude, -2 * Math.cos(omega), 1 - alpha / amplitude);
        }

        void set(double b0, double b1, double b2, double a0, double a1, double a2) {
            this.b0 = b0 / a0;
            this.b1 = b1 / a0;
            this.b2 = b2 / a0;
            this.a1 = a1 / a0;
            this.a2 = a2 / a0;
        }

        double process(double input) {
            double output = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1;
            x1 = input;
            y2 = y1;
            y1 = output;
            return output;
        }
    }
}
