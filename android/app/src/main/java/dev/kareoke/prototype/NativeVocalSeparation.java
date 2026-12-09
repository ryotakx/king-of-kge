package dev.kareoke.prototype;

import java.nio.ByteBuffer;

final class NativeVocalSeparation {
    static { System.loadLibrary("kareoke_dsp"); }

    static native long open(String path);
    static native boolean prepareDemucs(long handle, ByteBuffer input);
    static native int renderDemucs(long handle, ByteBuffer output, ByteBuffer pcm);
    static native void close(long handle);
}
