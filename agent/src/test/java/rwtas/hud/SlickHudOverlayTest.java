package rwtas.hud;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SlickHudOverlayTest {

    @Test
    void computeBoxWidthRespectsMinWidthAndAutoExpandsToLongestLine() {
        assertEquals(520.0f, SlickHudOverlay.computeBoxWidth(new float[]{120.0f, 340.0f}, 520.0f, 20.0f), 1e-4f);
        assertEquals(865.0f, SlickHudOverlay.computeBoxWidth(new float[]{640.0f, 845.0f, 400.0f}, 520.0f, 20.0f), 1e-4f);
        assertEquals(620.0f, SlickHudOverlay.computeBoxWidth(null, 620.0f, 20.0f), 1e-4f);
    }

    @Test
    void computeBoxHeightAccountsForLineHeightGapAndPadding() {
        // 2 lines * 19px + 1 gap * 2px + 14px vertical pad = 54px
        assertEquals(54.0f, SlickHudOverlay.computeBoxHeight(2, 19.0f, 2.0f, 14.0f), 1e-4f);
        // 6 lines * 19px + 5 gaps * 2px + 14px = 138px
        assertEquals(138.0f, SlickHudOverlay.computeBoxHeight(6, 19.0f, 2.0f, 14.0f), 1e-4f);
        // Clamps zero/negative line counts safely to 1 line
        assertEquals(33.0f, SlickHudOverlay.computeBoxHeight(0, 19.0f, 2.0f, 14.0f), 1e-4f);
    }

    @Test
    void truncateWithEllipsisCapsLongTextCleanly() {
        assertEquals("", SlickHudOverlay.truncateWithEllipsis(null, 10));
        assertEquals("short.rwtas", SlickHudOverlay.truncateWithEllipsis("short.rwtas", 20));
        assertEquals("very_long_file...", SlickHudOverlay.truncateWithEllipsis("very_long_filename_here.rwtas", 17));
        assertEquals(17, SlickHudOverlay.truncateWithEllipsis("very_long_filename_here.rwtas", 17).length());
    }

    @Test
    void formatIgtFormatsMinutesSecondsMillis() {
        assertEquals("00:00.000", SlickHudOverlay.formatIgt(-5));
        assertEquals("02:23.152", SlickHudOverlay.formatIgt(143152));
    }
}
