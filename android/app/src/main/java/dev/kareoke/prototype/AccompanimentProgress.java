package dev.kareoke.prototype;

import android.content.Context;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

final class AccompanimentProgress {
    private static final long FRESH_MS = 15_000;
    final String trackId;
    final int percent;

    private AccompanimentProgress(String trackId, int percent) {
        this.trackId = trackId;
        this.percent = percent;
    }

    static AccompanimentProgress read(Context context) {
        try (DataInputStream input = new DataInputStream(new FileInputStream(file(context)))) {
            String track = input.readUTF();
            int percent = input.readInt();
            long age = SystemClock.elapsedRealtime() - input.readLong();
            if (age >= 0 && age <= FRESH_MS && percent >= 0 && percent < 100)
                return new AccompanimentProgress(track, percent);
        } catch (IOException noProgress) {
            return null;
        }
        return null;
    }

    static void write(Context context, String trackId, int percent) {
        File destination = file(context);
        File staging = new File(destination.getPath() + ".part");
        try {
            try (DataOutputStream output = new DataOutputStream(new FileOutputStream(staging))) {
                output.writeUTF(trackId);
                output.writeInt(percent);
                output.writeLong(SystemClock.elapsedRealtime());
            }
            // The settings screen reads from a different process. Publish a whole snapshot.
            Os.rename(staging.getPath(), destination.getPath());
        } catch (IOException | ErrnoException error) {
            Log.w("KareokeAccompaniment", "cannot update accompaniment progress", error);
            staging.delete();
        }
    }

    static void clear(Context context) {
        file(context).delete();
    }

    private static File file(Context context) {
        return new File(context.getCacheDir(), "accompaniment-progress");
    }
}
