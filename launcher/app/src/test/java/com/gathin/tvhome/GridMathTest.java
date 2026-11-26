package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GridMathTest {

    @Test
    public void squareGridBehavesLikeBefore() {
        GridMath m = new GridMath(4, 4);
        assertEquals(4, m.spanCount());
        assertEquals(1, m.spanSize(0));
        assertEquals(1, m.spanSize(7));
        assertEquals(-1, m.up(2));          // dock: leave the grid
        assertEquals(1, m.up(5));           // first grid row -> dock, same column
        assertEquals(5, m.up(9));
        assertEquals(6, m.down(2, 12));     // dock -> first grid row
        assertEquals(10, m.down(6, 12));
        assertEquals(10, m.down(10, 12));   // last row: stay
        assertEquals(11, m.down(7, 12));    // short last row: clamp to the last item
    }

    @Test
    public void fourDockTilesOverFiveColumns() {
        GridMath m = new GridMath(4, 5);
        assertEquals(20, m.spanCount());
        assertEquals(5, m.spanSize(0));     // dock tiles are wider
        assertEquals(4, m.spanSize(4));
        // Down from the dock lands under the tile: dock 0,1,2,3 -> grid columns 0,1,3,4.
        assertEquals(4, m.down(0, 20));
        assertEquals(5, m.down(1, 20));
        assertEquals(7, m.down(2, 20));
        assertEquals(8, m.down(3, 20));
        // Up from the first grid row: columns 0..4 -> dock 0,1,2,2,3.
        assertEquals(0, m.up(4));
        assertEquals(1, m.up(5));
        assertEquals(2, m.up(6));
        assertEquals(2, m.up(7));
        assertEquals(3, m.up(8));
        assertEquals(4, m.up(9));           // second grid row -> first, same column
    }

    @Test
    public void edges() {
        GridMath m = new GridMath(4, 5);
        assertTrue(m.atLeftEdge(0));
        assertTrue(m.atRightEdge(3, 20));
        assertFalse(m.atRightEdge(2, 20));
        assertTrue(m.atLeftEdge(4));
        assertTrue(m.atRightEdge(8, 20));
        assertFalse(m.atLeftEdge(5));
        assertTrue(m.atRightEdge(19, 20));  // last item of a full row
        assertTrue(m.atRightEdge(10, 11));  // last item of a short row
    }

    @Test
    public void noDock() {
        GridMath m = new GridMath(0, 5);
        assertEquals(5, m.spanCount());
        assertEquals(1, m.spanSize(0));
        assertEquals(-1, m.up(2));
        assertEquals(7, m.down(2, 10));
        assertEquals(0, m.column(0));
        assertEquals(4, m.column(9));
    }

    @Test
    public void dockOnly() {
        GridMath m = new GridMath(3, 5);
        assertEquals(1, m.down(1, 3));      // nothing below: stay
        assertTrue(m.atRightEdge(2, 3));
    }

    @Test
    public void oneDockAppKeepsTheSizeOfAFullDock() {
        // A lone dock app used to span the whole row and blow up to the screen's width.
        GridMath m = new GridMath(1, 5);
        assertEquals(4, m.dockSlots);       // sized as one of four, like the default dock
        assertEquals(20, m.spanCount());
        assertEquals(20, m.spanSize(0));    // still ends the row, so the grid starts below it
        assertEquals(4, m.spanSize(1));
        assertEquals(1, m.down(0, 10));     // dock slot 0 -> grid column 0
        for (int p = 1; p <= 5; p++) assertEquals(0, m.up(p));   // whole first row -> the only dock app
        assertTrue(m.atLeftEdge(0));
        assertTrue(m.atRightEdge(0, 10));
    }

    @Test
    public void twoAndThreeDockAppsSitInTheirSlotsFromTheLeft() {
        GridMath two = new GridMath(2, 5);
        assertEquals(4, two.dockSlots);
        assertEquals(5, two.spanSize(0));
        assertEquals(15, two.spanSize(1));  // last dock app takes the rest of the row
        assertEquals(2, two.down(0, 20));   // slot 0 -> column 0
        assertEquals(3, two.down(1, 20));   // slot 1 -> column 1
        assertEquals(1, two.up(6));         // column 4 -> nearest dock app, clamped to the last one
        assertTrue(two.atRightEdge(1, 20));

        GridMath three = new GridMath(3, 5);
        assertEquals(4, three.dockSlots);
        assertEquals(10, three.spanSize(2));
        assertEquals(3 + 3, three.down(2, 20));   // slot 2 -> column 3
    }

    @Test
    public void fullDockOverMoreColumnsIsUnchanged() {
        GridMath m = new GridMath(5, 5);
        assertEquals(5, m.dockSlots);
        assertEquals(5, m.spanCount());
        assertEquals(1, m.spanSize(4));
    }

    @Test
    public void narrowGridCapsTheSlots() {
        GridMath m = new GridMath(1, 3);
        assertEquals(3, m.dockSlots);       // never more slots than grid columns
        assertEquals(3, m.spanSize(0));
    }

    @Test
    public void dockSpansAlwaysFillExactlyOneRow() {
        for (int columns = 1; columns <= 7; columns++) {
            for (int dock = 1; dock <= columns; dock++) {
                GridMath m = new GridMath(dock, columns);
                int sum = 0;
                for (int p = 0; p < dock; p++) sum += m.spanSize(p);
                assertEquals("dock " + dock + " over " + columns, m.spanCount(), sum);
                assertTrue(m.dockSlots >= dock);
                for (int g = dock; g < dock + columns; g++) {
                    int up = m.up(g);
                    assertTrue("up from " + g + " lands in the dock", up >= 0 && up < dock);
                    int down = m.down(up, dock + columns);
                    assertTrue("down from the dock lands in the first grid row", down >= dock && down < dock + columns);
                }
            }
        }
    }

    @Test
    public void columnMapping() {
        assertEquals(0, GridMath.mapColumn(0, 4, 5));
        assertEquals(4, GridMath.mapColumn(3, 4, 5));
        assertEquals(2, GridMath.mapColumn(2, 5, 4));
        assertEquals(3, GridMath.mapColumn(4, 5, 4));
        assertEquals(2, GridMath.mapColumn(0, 1, 5));   // one tile spanning the row sits over the middle column
        assertEquals(0, GridMath.mapColumn(4, 5, 1));
        assertEquals(15, GridMath.lcm(3, 5));
        assertEquals(4, GridMath.lcm(4, 4));
    }
}
