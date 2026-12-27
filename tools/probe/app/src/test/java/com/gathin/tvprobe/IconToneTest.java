package com.gathin.tvprobe;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class IconToneTest {
    private static final int N = 40;

    private interface Paint {
        int at(int x, int y);
    }

    private static int[] draw(Paint p) {
        int[] px = new int[N * N];
        for (int i = 0; i < px.length; i++) px[i] = p.at(i % N, i / N);
        return px;
    }

    private static boolean middle(int x, int y) {
        return x >= 15 && x < 25 && y >= 15 && y < 25;
    }

    private static int at(int[] a, int x, int y) {
        return a[y * N + x];
    }

    @Test
    public void plateDisappearsAndDrawingStays() {
        int[] a = IconTone.stencil(draw((x, y) -> middle(x, y) ? 0xFFFFFFFF : 0xFFE50914), N);
        assertEquals(255, at(a, 20, 20));
        assertEquals(0, at(a, 5, 20));
    }

    @Test
    public void darkDrawingOnLightPlateStaysVisible() {
        int[] a = IconTone.stencil(draw((x, y) -> middle(x, y) ? 0xFF111111 : 0xFFFFFFFF), N);
        assertEquals(255, at(a, 20, 20));
        assertEquals(0, at(a, 5, 20));
    }

    @Test
    public void flatDrawingWithoutPlateIsSolid() {
        int[] a = IconTone.stencil(draw((x, y) -> x + y < 40 && x > 4 && y > 4 ? 0xFF202020 : 0), N);
        assertEquals(255, at(a, 10, 10));
        assertEquals(0, at(a, 38, 38));
    }

    @Test
    public void plainPlateFallsBackToSolidInsteadOfNothing() {
        int[] a = IconTone.stencil(draw((x, y) -> 0xFF3366CC), N);
        assertEquals(255, at(a, 20, 20));
    }

    @Test
    public void darkestShadeStaysVisible() {
        int[] a = IconTone.stencil(draw((x, y) -> x + y > 45 || x < 3 ? 0 : x < 15 ? 0xFF000000 : 0xFFFFFFFF), N);
        assertTrue(at(a, 8, 10) >= 100 && at(a, 8, 10) < 130);
        assertEquals(255, at(a, 20, 10));
    }

    @Test
    public void plateOutlineLeavesNoRing() {
        int[] a = IconTone.stencil(draw((x, y) -> {
            double d = Math.hypot(x - 19.5, y - 19.5);
            return middle(x, y) ? 0xFFFFFFFF : d < 18 ? 0xFFE50914 : d < 19 ? 0xF0400000 : 0;
        }), N);
        assertEquals(255, at(a, 20, 20));
        for (int x = 0; x < 12; x++) assertEquals(0, at(a, x, 20));
    }

    @Test
    public void figureWithGapsIsNotAPlate() {
        int[] a = IconTone.stencil(draw((x, y) -> y < 6 && (x < 8 || x > 11) ? 0 : 0xFF8BC34A), N);
        assertEquals(255, at(a, 20, 20));
    }

    @Test
    public void seeThroughIconBecomesSolid() {
        int[] a = IconTone.stencil(draw((x, y) -> middle(x, y) ? 0x99FFFFFF : 0), N);
        assertEquals(255, at(a, 20, 20));
        assertEquals(0, at(a, 5, 5));
    }

    @Test
    public void visiblePartIsASquareAroundTheDrawing() {
        int[] a = new int[N * N];
        for (int y = 10; y < 20; y++) for (int x = 4; x < 34; x++) a[y * N + x] = 255;
        assertArrayEquals(new int[]{4, 0, 30}, IconTone.visible(a, N));
        assertArrayEquals(new int[]{0, 0, N}, IconTone.visible(new int[N * N], N));
    }

    @Test
    public void emptyIconGivesEmptyStencil() {
        for (int v : IconTone.stencil(new int[N * N], N)) assertEquals(0, v);
    }
}
