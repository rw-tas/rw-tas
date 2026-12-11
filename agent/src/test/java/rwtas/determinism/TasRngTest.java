package rwtas.determinism;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TasRngTest {

    @Test
    void identicalSeedsProduceIdenticalSequences() {
        TasRng r1 = new TasRng(12345L);
        TasRng r2 = new TasRng(12345L);

        for (int i = 0; i < 1000; i++) {
            assertEquals(r1.nextLong(), r2.nextLong());
            assertEquals(r1.nextInt(100), r2.nextInt(100));
            assertEquals(r1.nextIntRangeInclusive(-110, 110), r2.nextIntRangeInclusive(-110, 110));
            assertEquals(r1.nextFloatRange(-10.0f, 10.0f), r2.nextFloatRange(-10.0f, 10.0f));
            assertEquals(r1.nextDouble(), r2.nextDouble());
        }
        assertEquals(r1.getState(), r2.getState());
        assertEquals(r1.getCallCount(), r2.getCallCount());
    }

    @Test
    void restoreReplaysExactMidpointSequence() {
        TasRng rng = new TasRng(987654321L);
        for (int i = 0; i < 250; i++) {
            rng.nextInt(1000);
        }
        long savedState = rng.getState();
        long savedCalls = rng.getCallCount();

        double[] expected = new double[200];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = rng.nextDouble();
        }

        rng.restore(savedState, savedCalls);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], rng.nextDouble(), "Diverged at step " + i);
        }
    }

    @Test
    void boundsAndSimTickDepthNestingAreSafe() {
        TasRng rng = new TasRng(42L);
        assertEquals(0, rng.nextInt(0));
        assertEquals(5, rng.nextIntRangeInclusive(5, 5));
        for (int i = 0; i < 500; i++) {
            int v = rng.nextIntRangeInclusive(-50, 50);
            assertTrue(v >= -50 && v <= 50);
            double d = rng.nextDouble();
            assertTrue(d >= 0.0 && d < 1.0);
        }

        assertFalse(TasRng.isInSimTick());
        TasRng.enterSimTick();
        assertTrue(TasRng.isInSimTick());
        TasRng.enterSimTick();
        assertTrue(TasRng.isInSimTick());
        TasRng.exitSimTick();
        assertTrue(TasRng.isInSimTick());
        TasRng.exitSimTick();
        assertFalse(TasRng.isInSimTick());
        TasRng.exitSimTick(); // underflow safe
        assertFalse(TasRng.isInSimTick());
    }
}
