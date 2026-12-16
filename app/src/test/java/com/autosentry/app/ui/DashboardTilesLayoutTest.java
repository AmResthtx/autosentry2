package com.autosentry.app.ui;

import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Every reading the owner picks gets a gauge they can see, not only the first row: a sixth
 * pick on a 5-across tablet has to land on a second row inside the dashboard. Built like the
 * dashboard in activity_main.xml (scrolling page, grid of gauges, button under it).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = android.app.Application.class)
public class DashboardTilesLayoutTest {

    @Test
    public void sixthAndSeventhGaugesShowOnASecondRow_whenThePageIsShort() {
        checkAllTilesShow(7, 5, 1100, 2000);
    }

    @Test
    public void sixthAndSeventhGaugesShowOnASecondRow_whenThePageScrolls() {
        checkAllTilesShow(7, 5, 1100, 300);
    }

    @Test
    public void manyGaugesOnAPhoneAllShow() {
        checkAllTilesShow(12, 3, 700, 900);
    }

    @Test
    public void afterFittingEveryGaugeIsInsideTheScreen() {
        Context context = ApplicationProvider.getApplicationContext();
        int width = 1500, height = 550;
        GridLayout grid = new GridLayout(context);
        grid.setColumnCount(5);
        View[] tiles = new View[7];
        for (int i = 0; i < tiles.length; i++) {
            GaugeTileView tile = new GaugeTileView(context);
            tile.configure("Reading " + i, "", null, i + 1);
            grid.addView(tile, MainActivity.tileParams(6));
            tiles[i] = tile;
        }
        measure(grid, width);
        assertTrue("7 gauges at 5 per row should overflow 550 px first, grid " + grid.getHeight(),
                grid.getHeight() > height);

        // What the dashboard does after each layout: re-flow the same grid with more per row.
        grid.setColumnCount(TileFit.columnsToFit(tiles.length, 5, width, height));
        measure(grid, width);
        for (int i = 0; i < tiles.length; i++) {
            assertTrue("gauge " + (i + 1) + " ends at " + tiles[i].getBottom() + " px, past " + height,
                    tiles[i].getBottom() <= height && tiles[i].getHeight() > 0);
        }
    }

    private static void measure(View grid, int width) {
        grid.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        grid.layout(0, 0, width, grid.getMeasuredHeight());
    }

    private static void checkAllTilesShow(int count, int columns, int width, int height) {
        Context context = ApplicationProvider.getApplicationContext();
        ScrollView page = new ScrollView(context);
        page.setFillViewport(true);
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        page.addView(column, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        GridLayout grid = new GridLayout(context);
        grid.setColumnCount(columns);
        column.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        Button below = new Button(context);
        column.addView(below, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        View[] tiles = new View[count];
        for (int i = 0; i < count; i++) {
            GaugeTileView tile = new GaugeTileView(context);
            tile.configure("Reading " + i, "", null, i + 1);
            grid.addView(tile, MainActivity.tileParams(6));
            tiles[i] = tile;
        }

        page.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        page.layout(0, 0, width, height);

        StringBuilder all = new StringBuilder("grid " + grid.getWidth() + "x" + grid.getHeight() + ":");
        for (View t : tiles) {
            all.append(" [").append(t.getLeft()).append(',').append(t.getTop()).append(' ')
                    .append(t.getWidth()).append('x').append(t.getHeight()).append(']');
        }
        int rows = (count + columns - 1) / columns;
        for (int i = 0; i < count; i++) {
            View t = tiles[i];
            String where = "tile " + (i + 1) + " — " + all;
            assertTrue("no size: " + where, t.getWidth() > 0 && t.getHeight() > 0);
            assertTrue("outside the grid: " + where, t.getBottom() <= grid.getHeight() && t.getRight() <= grid.getWidth());
            int row = i / columns;
            if (row > 0) {
                View above = tiles[i - columns];
                assertTrue("not under the row above: " + where, t.getTop() >= above.getBottom());
            }
        }
        assertTrue("grid shorter than its rows: " + all,
                grid.getHeight() >= rows * tiles[0].getHeight());
        assertTrue("button overlaps the gauges: " + all, below.getTop() >= grid.getBottom());
    }
}
