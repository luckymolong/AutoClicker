package com.autoclick.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

public class RandomizerTest {

    @Test
    public void offset_zeroRadius_returnsZero() {
        Random r = new Random(1);
        for (int i = 0; i < 100; i++) {
            assertEquals(0, Randomizer.offset(r, 0));
            assertEquals(0, Randomizer.offset(r, -5));
        }
    }

    @Test
    public void offset_withinBounds() {
        Random r = new Random(42);
        int radius = 30;
        for (int i = 0; i < 5000; i++) {
            int v = Randomizer.offset(r, radius);
            assertTrue("offset out of bounds: " + v, v >= -radius && v <= radius);
        }
    }

    @Test
    public void coordinate_neverNegative() {
        Random r = new Random(7);
        for (int i = 0; i < 2000; i++) {
            int v = Randomizer.coordinate(r, 10, 100);
            assertTrue(v >= 0);
        }
    }

    @Test
    public void nextDelay_hasMinimumOne() {
        Random r = new Random(3);
        for (int i = 0; i < 1000; i++) {
            long d = Randomizer.nextDelayMs(r, 0, 0, 5000);
            assertTrue("delay must be >= 1", d >= 1L);
        }
    }

    @Test
    public void nextDelay_combinesIntervalAndActionDelay() {
        Random r = new Random(11);
        long d = Randomizer.nextDelayMs(r, 100, 50, 0);
        assertEquals(150L, d);
        long d2 = Randomizer.nextDelayMs(r, 200, 0, 0);
        assertEquals(200L, d2);
    }

    @Test
    public void nextDelay_jitterWithinBounds() {
        Random r = new Random(99);
        int jitter = 20;
        for (int i = 0; i < 3000; i++) {
            long d = Randomizer.nextDelayMs(r, 100, 0, jitter);
            assertTrue("delay out of range: " + d, d >= 80L && d <= 120L);
        }
    }
}
