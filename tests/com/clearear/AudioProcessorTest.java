package com.clearear;

public final class AudioProcessorTest {
    private static final int RATE = 48000;

    public static void main(String[] args) {
        AudioProcessor.Controls flat = new AudioProcessor.Controls(0, 0, 0, 0);
        double lowFrequency = level(30, 0.02, flat);
        double speechFrequency = level(1000, 0.02, flat);
        require(lowFrequency < speechFrequency * 0.2, "high-pass filter must reduce rumble");

        double flatHigh = level(4000, 0.02, flat);
        double boostedHigh = level(4000, 0.02, new AudioProcessor.Controls(0, 0, 6, 0));
        require(boostedHigh > flatHigh * 1.8, "high EQ should boost high frequencies");

        double quiet = level(1000, 0.02, flat);
        double loud = level(1000, 0.5, flat);
        require(loud / quiet < 15, "compressor should reduce the loud-to-quiet ratio");

        AudioProcessor processor = new AudioProcessor(RATE);
        short[] samples = new short[4096];
        for (int i = 0; i < samples.length; i++) samples[i] = i % 2 == 0 ? Short.MAX_VALUE : Short.MIN_VALUE;
        processor.process(samples, samples.length, new AudioProcessor.Controls(12, 12, 12, 18));
        for (short sample : samples) require(Math.abs((int) sample) <= 8192, "hard ceiling exceeded");
        System.out.println("AudioProcessor tests passed");
    }

    private static double level(double frequency, double amplitude, AudioProcessor.Controls controls) {
        short[] samples = new short[RATE];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = (short) Math.round(32767 * amplitude * Math.sin(2 * Math.PI * frequency * i / RATE));
        }
        new AudioProcessor(RATE).process(samples, samples.length, controls);
        double sum = 0;
        for (int i = RATE / 2; i < samples.length; i++) sum += (double) samples[i] * samples[i];
        return Math.sqrt(sum / (RATE / 2));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
