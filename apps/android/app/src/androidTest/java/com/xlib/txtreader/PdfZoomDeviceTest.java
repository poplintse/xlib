package com.xlib.txtreader;

import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Actual two-finger input through the PDF reader window, on a disposable emulator. */
@RunWith(AndroidJUnit4.class)
public class PdfZoomDeviceTest {
    private final Instrumentation instrument = InstrumentationRegistry.getInstrumentation();
    private PdfPageView view;
    private final int[] screen = new int[2];
    private long down;
    private int singlePointerId;

    private static Object field(Object object, String name) {
        try { Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object); }
        catch (Exception error) { throw new AssertionError(error); }
    }
    private void waitFor(BooleanSupplier check) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 20000;
        while (SystemClock.uptimeMillis() < deadline) {
            instrument.waitForIdleSync(); if (check.getAsBoolean()) return; Thread.sleep(40);
        }
        fail("PDF reader did not become ready");
    }
    private float geometry(String name) {
        AtomicReference<Float> result = new AtomicReference<>();
        instrument.runOnMainSync(() -> {
            try { Method method = PdfPageView.class.getDeclaredMethod(name); method.setAccessible(true); result.set((float)method.invoke(view)); }
            catch (Exception error) { throw new AssertionError(error); }
        });
        return result.get();
    }
    private void event(int action, float... xy) throws Exception {
        int count = xy.length / 2;
        if (action == MotionEvent.ACTION_DOWN) singlePointerId = 0;
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coordinates = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            properties[i] = new MotionEvent.PointerProperties(); properties[i].id = count == 1 ? singlePointerId : i;
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coordinates[i] = new MotionEvent.PointerCoords();
            coordinates[i].x = screen[0]+xy[i*2]; coordinates[i].y = screen[1]+xy[i*2+1];
            coordinates[i].pressure = coordinates[i].size = 1;
        }
        Thread.sleep(24);
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, count, properties,
                coordinates, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        instrument.sendPointerSync(event); event.recycle(); instrument.waitForIdleSync();
        if ((action & MotionEvent.ACTION_MASK) == MotionEvent.ACTION_POINTER_UP)
            singlePointerId = (action >> MotionEvent.ACTION_POINTER_INDEX_SHIFT) == 0 ? 1 : 0;
    }
    private void begin(float x, float y, float span) throws Exception {
        down = SystemClock.uptimeMillis();
        event(MotionEvent.ACTION_DOWN, x-span*.5f, y);
        event(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), x-span*.5f, y, x+span*.5f, y);
        event(MotionEvent.ACTION_MOVE, x-span, y, x+span, y);
    }
    private void scale(float oldX, float oldY, float x, float y, float halfSpan) throws Exception {
        float px = (oldX-geometry("left"))/geometry("scale"), py = (oldY-geometry("top"))/geometry("scale");
        event(MotionEvent.ACTION_MOVE, x-halfSpan, y, x+halfSpan, y);
        assertEquals("Pinch horizontal focus", x, geometry("left")+px*geometry("scale"), 1);
        assertEquals("Pinch vertical focus", y, geometry("top")+py*geometry("scale"), 1);
    }
    private void liftAndDrag(float x, float y, float span, int lifted, float moveY) throws Exception {
        float left = geometry("left"), top = geometry("top");
        event(MotionEvent.ACTION_POINTER_UP | (lifted << MotionEvent.ACTION_POINTER_INDEX_SHIFT), x-span, y, x+span, y);
        float remainingX = lifted == 0 ? x+span : x-span;
        event(MotionEvent.ACTION_MOVE, remainingX, y);
        assertEquals(left, geometry("left"), 1); assertEquals(top, geometry("top"), 1);
        event(MotionEvent.ACTION_MOVE, remainingX+10, y+moveY);
        assertEquals(left+10, geometry("left"), 1); assertEquals(top+moveY, geometry("top"), 1);
        event(MotionEvent.ACTION_UP, remainingX+10, y+moveY);
    }
    private void assertLandmark(float x, float y) {
        instrument.runOnMainSync(() -> {
            Bitmap image = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
            view.draw(new Canvas(image)); int color = image.getPixel(Math.round(x), Math.round(y)); image.recycle();
            assertTrue("Original red PDF landmark must stay under the fingers", Color.red(color)>200 && Color.green(color)<50 && Color.blue(color)<50);
        });
    }

    @Test public void realPdfPinchKeepsFocusWithCropAndEitherFingerLift() throws Exception {
        assertTrue("Use a disposable emulator", android.os.Build.HARDWARE.contains("ranchu") || android.os.Build.HARDWARE.contains("goldfish"));
        Context context = instrument.getTargetContext(); context.deleteDatabase("xlib.db");
        context.getSharedPreferences("xlib_reader", 0).edit().clear().commit(); PdfCropSettings.reset();
        PDFBoxResourceLoader.init(context);
        LocalDatabase database = LocalDatabase.open(context, context.getSharedPreferences("xlib_reader", 0));
        DocumentReaderActivity activity = null;
        try {
            File directory = new File(context.getFilesDir(), "books"); directory.mkdirs();
            File file = new File(directory, "pdf-zoom.pdf");
            try (PDDocument document = new PDDocument()) {
                PDPage page = new PDPage(new PDRectangle(800, 800)); document.addPage(page);
                try (PDPageContentStream out = new PDPageContentStream(document, page)) {
                    out.setNonStrokingColor(255, 0, 0); out.addRect(495, 385, 50, 50); out.fill();
                }
                document.save(file);
            }
            Book book = new Book(); book.id = 994; book.title = book.sourceName = "pdf-zoom.pdf";
            book.format = "pdf"; book.encoding = "UTF-8"; book.path = file.getAbsolutePath(); book.fileSize = file.length();
            assertTrue(database.saveBooks(List.of(book), null, 0, 0));
            byte[] original = java.nio.file.Files.readAllBytes(file.toPath());
            activity = (DocumentReaderActivity)instrument.startActivitySync(new Intent(context, DocumentReaderActivity.class)
                    .putExtra("bookId", book.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            DocumentReaderActivity reader = activity;
            waitFor(() -> field(reader, "sync") != null && ((DocumentSyncSession)field(reader, "sync")).canRead() && reader.hasWindowFocus());
            view = (PdfPageView)field(reader, "pdfView");
            instrument.runOnMainSync(() -> view.getLocationOnScreen(screen));
            float x = geometry("left")+520f/800*((PdfDocument.Page)field(view,"page")).bitmap.getWidth()*geometry("scale");
            float y = geometry("top")+400f/800*((PdfDocument.Page)field(view,"page")).bitmap.getHeight()*geometry("scale");
            // Exceed the platform's 27 mm minimum scaling span at the emulator's density.
            float span = view.getWidth()*.22f;
            DocumentLocator position = database.loadBooks().get(0).locator;
            long updatedAt = database.loadBooks().get(0).updatedAt;
            assertLandmark(x, y);
            begin(x, y, span);
            scale(x, y, x, y, span*1.35f);
            scale(x, y, x, y, span*1.5f);
            assertTrue("Real input must increase PDF zoom", (float)field(view, "zoom")>1.2f);
            assertLandmark(x, y);
            liftAndDrag(x, y, span*1.5f, 0, 0);
            // Asymmetric crop and an existing vertical offset use the same source coordinates.
            instrument.runOnMainSync(() -> {
                view.crop(new PdfCropSettings(true, 25, 5)); view.zoomBy(1.5f); view.position(.04);
            });
            x = view.getWidth()*.57f; y = view.getHeight()*.48f;
            begin(x, y, span);
            scale(x, y, x+8, y+6, span*1.4f);
            scale(x+8, y+6, x+16, y+12, span*1.75f);
            scale(x+16, y+12, x+10, y+8, span*1.5f);
            liftAndDrag(x+10, y+8, span*1.5f, 1, 14);
            assertEquals("Display zoom must not create a reading event", updatedAt, database.loadBooks().get(0).updatedAt);
            assertEquals(position, database.loadBooks().get(0).locator);
            assertArrayEquals(original, java.nio.file.Files.readAllBytes(file.toPath()));
        } finally {
            if (activity != null) {
                DocumentReaderActivity reader = activity;
                ExecutorService worker = (ExecutorService)field(reader, "worker");
                instrument.runOnMainSync(reader::finish); assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS)); instrument.waitForIdleSync();
            }
            database.close(); PdfCropSettings.reset();
        }
    }
}
