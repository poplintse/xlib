package com.xlib.txtreader;

import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,35})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PdfZoomTest {
    private ActivityController<Activity> controller;
    private PdfPageView view;
    private long down, time;
    private int readingEvents, turns;
    private int singlePointerId;

    @Before public void setup() { PdfCropSettings.reset(); }
    @After public void cleanup() {
        if (view != null) view.release();
        if (controller != null) controller.pause().stop().destroy();
        PdfCropSettings.reset();
    }

    private void page(int height, boolean cropped) {
        controller = Robolectric.buildActivity(Activity.class).setup();
        view = new PdfPageView(controller.get(), new PdfPageView.Listener() {
            public void selectionChanged(boolean selected) { }
            public void panned(double y) { readingEvents++; }
            public void turned(int direction) { turns++; }
        });
        controller.get().setContentView(view, new FrameLayout.LayoutParams(600, 600));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        view.layout(0, 0, 600, 600);
        Bitmap bitmap = Bitmap.createBitmap(1000, height, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(Color.WHITE);
        view.page(new PdfDocument.Page(bitmap, "", List.of(), 1000, height), 0);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        if (cropped) view.crop(new PdfCropSettings(true, 25, 5));
        down = time = SystemClock.uptimeMillis();
    }

    private float geometry(String name) throws Exception {
        Method method = PdfPageView.class.getDeclaredMethod(name);
        method.setAccessible(true);
        return (float) method.invoke(view);
    }

    private void event(int action, float... xy) {
        int count = xy.length / 2;
        if (action == MotionEvent.ACTION_DOWN) singlePointerId = 0;
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coordinates = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            properties[i] = new MotionEvent.PointerProperties();
            properties[i].id = count == 1 ? singlePointerId : i;
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coordinates[i] = new MotionEvent.PointerCoords();
            coordinates[i].x = xy[i*2]; coordinates[i].y = xy[i*2+1];
            coordinates[i].pressure = coordinates[i].size = 1;
        }
        MotionEvent event = MotionEvent.obtain(down, time += 16, action, count, properties,
                coordinates, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        view.onTouchEvent(event);
        event.recycle();
        if ((action & MotionEvent.ACTION_MASK) == MotionEvent.ACTION_POINTER_UP)
            singlePointerId = (action >> MotionEvent.ACTION_POINTER_INDEX_SHIFT) == 0 ? 1 : 0;
    }

    private void begin(float x, float y) {
        event(MotionEvent.ACTION_DOWN, x-100, y);
        event(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), x-100, y, x+100, y);
        event(MotionEvent.ACTION_MOVE, x-160, y, x+160, y);
    }

    private void scale(float oldX, float oldY, float x, float y, float halfSpan) throws Exception {
        float pageX = (oldX-geometry("left"))/geometry("scale");
        float pageY = (oldY-geometry("top"))/geometry("scale");
        event(MotionEvent.ACTION_MOVE, x-halfSpan, y, x+halfSpan, y);
        assertEquals("PDF point must follow the fingers horizontally", x, geometry("left")+pageX*geometry("scale"), .02f);
        assertEquals("PDF point must follow the fingers vertically", y, geometry("top")+pageY*geometry("scale"), .02f);
    }

    @Test public void offCenterPinchKeepsTheRenderedPagePointUnderTheFingers() throws Exception {
        page(1000, false);
        begin(390, 230);
        // Mark the document point below the fingers, then check the rendered pixel too.
        java.lang.reflect.Field field = PdfPageView.class.getDeclaredField("page"); field.setAccessible(true);
        Bitmap source = ((PdfDocument.Page)field.get(view)).bitmap;
        int px = Math.round((390-geometry("left"))/geometry("scale"));
        int py = Math.round((230-geometry("top"))/geometry("scale"));
        android.graphics.Paint paint = new android.graphics.Paint(); paint.setColor(Color.RED);
        new Canvas(source).drawRect(px-8, py-8, px+8, py+8, paint);
        scale(390, 230, 390, 230, 200);
        scale(390, 230, 390, 230, 240);
        assertTrue("The gesture must actually zoom in", geometry("scale") > .6f);
        // Robolectric native rasterization requires API 26+. Geometry is tested on both APIs.
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            Bitmap display = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888);
            view.draw(new Canvas(display));
            assertEquals("The visible landmark must stay between the fingers", Color.RED, display.getPixel(390, 230));
            display.recycle();
        }
        assertEquals(0, readingEvents); assertEquals(0, turns);
    }

    @Test public void croppedScrolledPageFollowsMovingPinchCenterInBothDirections() throws Exception {
        page(1600, true);
        view.position(.25);
        begin(380, 340);
        scale(380, 340, 390, 346, 210);
        scale(390, 346, 400, 352, 270);
        scale(400, 352, 395, 348, 230);
        scale(395, 348, 390, 344, 200);
        assertEquals(0, readingEvents); assertEquals(0, turns);
    }

    @Test public void liftingEitherFingerThenDraggingDoesNotReusePrePinchCoordinates() throws Exception {
        for (int lifted = 0; lifted < 2; lifted++) {
            if (view != null) { view.release(); controller.pause().stop().destroy(); }
            page(1000, false);
            begin(300, 300);
            scale(300, 300, 300, 300, 240);
            float left = geometry("left"), top = geometry("top");
            event(MotionEvent.ACTION_POINTER_UP | (lifted << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 60, 300, 540, 300);
            float remainingX = lifted == 0 ? 540 : 60;
            event(MotionEvent.ACTION_MOVE, remainingX, 300);
            assertEquals("Lifting a finger must not jump horizontally", left, geometry("left"), .02f);
            assertEquals("Lifting a finger must not jump vertically", top, geometry("top"), .02f);
            event(MotionEvent.ACTION_MOVE, remainingX+12, 318);
            assertEquals(left+12, geometry("left"), .02f);
            assertEquals(top+18, geometry("top"), .02f);
            event(MotionEvent.ACTION_UP, remainingX+12, 318);
        }
        assertEquals(0, readingEvents); assertEquals(0, turns);
    }

    @Test public void zoomLimitsKeepThePageBoundedAndAllowPanningAtMaximumZoom() throws Exception {
        page(1000, false);
        begin(300, 300);
        scale(300, 300, 300, 300, 400);
        scale(300, 300, 300, 300, 800);
        assertEquals(3f, geometry("scale"), .001f);
        scale(300, 300, 305, 306, 900);
        assertEquals(3f, geometry("scale"), .001f);
        event(MotionEvent.ACTION_MOVE, 145, 306, 465, 306);
        assertEquals(.6f, geometry("scale"), .001f);
        assertEquals(0, geometry("left"), .001f);
        assertEquals(0, geometry("top"), .001f);
    }

    @Test public void twoFingerMotionBeforeScaleThresholdDoesNotPanAsASingleFinger() throws Exception {
        page(1000, false);
        view.zoomBy(2);
        float left = geometry("left"), top = geometry("top");
        event(MotionEvent.ACTION_DOWN, 100, 100);
        event(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 100, 100, 300, 100);
        event(MotionEvent.ACTION_MOVE, 102, 105, 302, 105);
        assertEquals(left, geometry("left"), .02f);
        assertEquals(top, geometry("top"), .02f);
    }
}
