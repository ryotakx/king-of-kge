package dev.kareoke.prototype;
final class NativeEngine {
    static { System.loadLibrary("kareoke_dsp"); }
    static native long open(String path);
    static native void validateAccompaniment(String path, int rate, int channels, long frames);
    static native void attachAccompaniment(long handle, String path);
    static native boolean hasAccompaniment(long handle);
    static native void selectAccompaniment(long handle, boolean selected);
    static native void setAccompanimentMix(long handle, float mix);
    static native void setVocalSolo(long handle, boolean enabled);
    static native void setPitchAndSpeed(long handle, double semitones, double speed);
    static native void configure(long handle, long startFrame, long endFrame, double semitones, double speed);
    static native int rate(long handle);
    static native int channels(long handle);
    static native long totalFrames(long handle);
    static native void stats(long handle, long[] values);
    static native int render(long handle, float[] samples);
    static native void close(long handle);
}
