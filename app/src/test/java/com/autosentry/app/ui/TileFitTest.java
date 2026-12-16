package com.autosentry.app.ui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TileFitTest {
    // A tablet in landscape: the grid is 1500 px wide with about 600 px of screen under the header.

    @Test
    public void fiveGaugesKeepTheOwnersFivePerRow() {
        assertEquals(5, TileFit.columnsToFit(5, 5, 1500, 600));
    }

    @Test
    public void aSixthGaugeShrinksTheRowSoAllShowOnScreen() {
        // 5 per row would need two 300 px rows (600 px): that still fits.
        assertEquals(5, TileFit.columnsToFit(6, 5, 1500, 600));
        // With less room, two rows of 5 don't fit; two rows of 6 (250 px each) do.
        assertEquals(6, TileFit.columnsToFit(7, 5, 1500, 550));
    }

    @Test
    public void manyGaugesGetSmallerUntilTheyAllFit() {
        // 20 gauges in 600 px: 8 per row is 3 rows of 187 px = 561 px.
        assertEquals(8, TileFit.columnsToFit(20, 5, 1500, 600));
    }

    @Test
    public void neverMoreThanOneRowOfAll() {
        assertEquals(4, TileFit.columnsToFit(4, 3, 1000, 10));
    }

    @Test
    public void unknownSizeLeavesTheOwnersChoice() {
        assertEquals(5, TileFit.columnsToFit(12, 5, 0, 600));
        assertEquals(5, TileFit.columnsToFit(12, 5, 1500, 0));
        assertEquals(1, TileFit.columnsToFit(3, 0, 0, 0));
    }
}
