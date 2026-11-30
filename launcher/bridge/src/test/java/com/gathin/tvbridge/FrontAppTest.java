package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class FrontAppTest {

    @Test
    public void firstLookGoesBackAnHour() {
        assertEquals(1_000_000 - 3_600_000, FrontApp.queryStart(0, 1_000_000));
    }

    @Test
    public void laterLooksOverlapTheLastOne() {
        assertEquals(10_000 - FrontApp.OVERLAP_MS, FrontApp.queryStart(10_000, 11_000));
        assertEquals(2_000, FrontApp.OVERLAP_MS);
    }
}
