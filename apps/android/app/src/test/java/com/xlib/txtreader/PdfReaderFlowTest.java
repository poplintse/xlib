package com.xlib.txtreader;

import static org.junit.Assert.*;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.function.BooleanSupplier;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PdfReaderFlowTest {
    private Context context;
    private LocalDatabase database;
    private ActivityController<DocumentReaderActivity> controller;
    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication(); context.deleteDatabase("xlib.db");
        context.getSharedPreferences("xlib_reader", 0).edit().clear().commit();
        database = LocalDatabase.open(context, context.getSharedPreferences("xlib_reader", 0));
    }
    @After public void teardown() throws Exception {
        if (controller != null) controller.pause().stop().destroy();
        database.close();
    }
    private Book book(String password) throws Exception {
        File directory = new File(context.getFilesDir(), "books"); directory.mkdirs();
        File target = new File(directory, "flow.pdf");
        Files.copy(PdfDocumentTest.fixture(context, "flow-source.pdf", password, true, true).toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Book b = new Book(); b.id = 88001; b.format = "pdf"; b.title = b.sourceName = "flow.pdf";
        b.path = target.getAbsolutePath(); b.fileSize = target.length(); b.encoding = "UTF-8";
        assertTrue(database.saveBooks(List.of(b), null, 0, 0)); return b;
    }
    private DocumentReaderActivity launch(Book b) {
        controller = Robolectric.buildActivity(DocumentReaderActivity.class,
                new Intent(context, DocumentReaderActivity.class).putExtra("bookId", b.id)).setup(); return controller.get();
    }
    private static Object field(Object o, String name) {
        try { Field f = o.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(o); }
        catch (Exception e) { throw new AssertionError(e); }
    }
    private static void waitFor(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + 15_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < end) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10); }
        Shadows.shadowOf(Looper.getMainLooper()).idle(); assertTrue("Asynchronous reader operation timed out", condition.getAsBoolean());
    }
    private static Button button(View root, String text) {
        if (root instanceof Button && text.contentEquals(((Button) root).getText())) return (Button) root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            Button b = button(((ViewGroup) root).getChildAt(i), text); if (b != null) return b;
        }
        return null;
    }
    @Test public void opensOfflineAndCommitsOnlySuccessfulNavigationThenRestoresOnReopen() throws Exception {
        Book b = book(null); final DocumentReaderActivity activity = launch(b);
        waitFor(() -> field(field(activity, "pdfView"), "page") != null);
        assertEquals(0, database.loadBooks().get(0).updatedAt);
        button(activity.getWindow().getDecorView(), "下一页").performClick();
        waitFor(() -> database.loadBooks().get(0).locator.page == 1);
        long time = database.loadBooks().get(0).updatedAt; assertTrue(time > 0);
        controller.pause().stop().destroy(); controller = null;
        final DocumentReaderActivity reopened = launch(database.loadBooks().get(0));
        waitFor(() -> field(field(reopened, "pdfView"), "page") != null);
        assertEquals(1, database.loadBooks().get(0).locator.page); assertEquals(time, database.loadBooks().get(0).updatedAt);
    }
    @Test public void passwordWrongRetryAndCancelCannotGenerateReadingTime() throws Exception {
        Book b = book("reader-test-only"); DocumentReaderActivity activity = launch(b);
        waitFor(() -> ShadowAlertDialog.getLatestAlertDialog() != null && ShadowAlertDialog.getLatestAlertDialog().isShowing());
        assertFalse((boolean) field(activity, "ready")); assertEquals(0, database.loadBooks().get(0).updatedAt);
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        EditText input = findInput(dialog.getWindow().getDecorView()); input.setText("wrong"); dialog.getButton(-1).performClick();
        final AlertDialog previous = dialog;
        waitFor(() -> ShadowAlertDialog.getLatestAlertDialog() != previous && ShadowAlertDialog.getLatestAlertDialog().isShowing());
        dialog = ShadowAlertDialog.getLatestAlertDialog(); findInput(dialog.getWindow().getDecorView()).setText("reader-test-only"); dialog.getButton(-1).performClick();
        waitFor(() -> field(field(activity, "pdfView"), "page") != null);
        assertEquals(0, database.loadBooks().get(0).updatedAt);
    }
    private static EditText findInput(View view) {
        if (view instanceof EditText) return (EditText) view;
        if (view instanceof ViewGroup) for (int i=0;i<((ViewGroup)view).getChildCount();i++) { EditText e=findInput(((ViewGroup)view).getChildAt(i)); if(e!=null)return e; }
        return null;
    }
}
