package com.autosentry.app.ui;

/**
 * How many gauges per row so that every picked gauge fits on the dashboard without
 * scrolling. Gauges are square, so each row is as tall as a gauge is wide: more per row
 * means smaller gauges and fewer rows. The owner's zoom setting is the fewest per row.
 */
final class TileFit {
    private TileFit() {
    }

    /**
     * @param count     gauges on the dashboard
     * @param preferred gauges per row the owner chose with the zoom buttons
     * @param width     width of the gauge grid, in pixels
     * @param height    height left for the gauge grid on screen, in pixels
     * @return {@code preferred} when everything already fits or the size isn't known yet,
     *         otherwise the fewest per row that fits, and at most all of them in one row
     */
    static int columnsToFit(int count, int preferred, int width, int height) {
        int columns = Math.max(1, preferred);
        if (count <= columns || width <= 0 || height <= 0) return columns;
        for (int c = columns; c < count; c++) {
            int rows = (count + c - 1) / c;
            if (rows * (width / c) <= height) return c;
        }
        return count;
    }
}
