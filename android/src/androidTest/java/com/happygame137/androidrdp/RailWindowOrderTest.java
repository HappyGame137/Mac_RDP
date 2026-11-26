package com.happygame137.androidrdp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.View;
import android.widget.FrameLayout;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.freerdp.freerdpcore.presentation.RailWindowManager;
import com.freerdp.freerdpcore.presentation.SessionView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.concurrent.FutureTask;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class RailWindowOrderTest {
    private FrameLayout canvas;
    private RailWindowManager windows;

    private void onMain(Runnable checks) throws Exception {
        FutureTask<Void> task = new FutureTask<>(checks, null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get();
    }

    @Before public void setUp() throws Exception {
        onMain(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            canvas = new FrameLayout(context);
            windows = new RailWindowManager(context, canvas, new SessionView(context), null);
        });
    }

    private void window(long id, int x, int size, int color) {
        int[] pixels = new int[size * size];
        Arrays.fill(pixels, color);
        windows.onWindowMove(id, x, x, size, size);
        windows.onWindowUpdate(id, size, size, pixels);
    }

    private int overlapPixel() {
        int spec = View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY);
        canvas.measure(spec, spec);
        canvas.layout(0, 0, 40, 40);
        Bitmap result = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888);
        canvas.draw(new Canvas(result));
        return result.getPixel(15, 15);
    }

    @Test public void menuStaysAboveActiveOwnerEvenWhenPixelsArriveOutOfOrder() throws Exception {
        onMain(() -> {
            windows.onMonitoredDesktop(new long[] {2, 1}, 1);
            window(2, 10, 12, Color.GREEN);
            window(1, 0, 32, Color.BLUE);
            assertEquals("Menu above its active owner", Color.GREEN, overlapPixel());
            windows.onMonitoredDesktop(null, 1);
            assertEquals(Color.GREEN, overlapPixel());
            windows.onWindowHide(2);
            assertEquals(Color.BLUE, overlapPixel());
            windows.onWindowMove(2, Integer.MIN_VALUE, Integer.MIN_VALUE, -1, -1);
            assertEquals(Color.GREEN, overlapPixel());
            windows.onMonitoredDesktop(new long[] {1, 2}, 2);
            assertEquals(Color.BLUE, overlapPixel());
            assertTrue(windows.hitsWindow(15, 15));
            assertFalse(windows.hitsWindow(39, 39));
            windows.clear();
            assertFalse(windows.hitsWindow(15, 15));
        });
    }

    @Test public void activeWindowIsUsedBeforeFirstStackingOrder() throws Exception {
        onMain(() -> {
            window(1, 0, 32, Color.BLUE);
            window(2, 10, 12, Color.GREEN);
            windows.onMonitoredDesktop(null, 1);
            assertEquals(Color.BLUE, overlapPixel());
        });
    }
}
