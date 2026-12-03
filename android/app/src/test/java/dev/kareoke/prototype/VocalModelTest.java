package dev.kareoke.prototype;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public final class VocalModelTest {
    @Test public void convertsSegmentLengthWithoutIntegerOverflow() {
        assertEquals(343_980, VocalModel.capacityFrames(44_100));
        assertEquals(374_400, VocalModel.capacityFrames(48_000));
        assertEquals(748_800, VocalModel.capacityFrames(96_000));
    }

    @Test public void rejectsInvalidSampleRate() {
        assertThrows(IllegalArgumentException.class, () -> VocalModel.capacityFrames(0));
    }
}
