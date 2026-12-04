package com.xlib.txtreader;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.SystemClock;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Disposable emulator checks for custom library/settings surfaces and their dialog controls. */
@RunWith(AndroidJUnit4.class)
public class ModernUiDeviceTest {
    private final Instrumentation instrument=InstrumentationRegistry.getInstrumentation();
    private final Context context=instrument.getTargetContext();
    private MainActivity activity;
    private Book book;
    private AccessibilityNodeInfo find(AccessibilityNodeInfo node,String label){if(node==null)return null;if(label.contentEquals(node.getText()==null?"":node.getText())||label.contentEquals(node.getContentDescription()==null?"":node.getContentDescription()))return node;for(int i=0;i<node.getChildCount();i++){AccessibilityNodeInfo child=find(node.getChild(i),label);if(child!=null)return child;}return null;}
    private void click(String label)throws Exception{long end=SystemClock.uptimeMillis()+8000;while(SystemClock.uptimeMillis()<end){AccessibilityNodeInfo node=find(instrument.getUiAutomation().getRootInActiveWindow(),label);if(node!=null){while(node!=null&&!node.isClickable())node=node.getParent();if(node!=null&&node.performAction(AccessibilityNodeInfo.ACTION_CLICK)){instrument.waitForIdleSync();return;}}Thread.sleep(60);}fail("Missing action: "+label);}
    private void invoke(String name,Class<?>[] types,Object...args){instrument.runOnMainSync(()->{try{Method method=MainActivity.class.getDeclaredMethod(name,types);method.setAccessible(true);method.invoke(activity,args);}catch(Exception error){throw new AssertionError(error);}});instrument.waitForIdleSync();}
    private void screenshot(String name)throws Exception{Thread.sleep(450);Bitmap image=instrument.getUiAutomation().takeScreenshot();try(FileOutputStream out=new FileOutputStream(new File(context.getExternalFilesDir(null),name))){assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,out));}image.recycle();}
    private void launch()throws Exception{
        launch("界面检查用书籍。\n".repeat(200));
    }
    private void launch(String text)throws Exception{
        assertTrue(android.os.Build.MODEL.contains("sdk")||android.os.Build.FINGERPRINT.contains("generic"));
        File directory=new File(context.getFilesDir(),"books");directory.mkdirs();File source=new File(directory,"modern-ui.txt");try(FileOutputStream out=new FileOutputStream(source)){out.write(text.getBytes(StandardCharsets.UTF_8));}
        book=new Book();book.id=999020;book.format="txt";book.title="界面检查用书籍";book.sourceName="modern-ui.txt";book.path=source.getAbsolutePath();book.fileSize=source.length();book.encoding="UTF-8";
        try(LocalDatabase db=LocalDatabase.open(context,context.getSharedPreferences("xlib_reader",0))){assertTrue(db.saveBooks(Arrays.asList(book),null,0,0));new ReadingPreferences(db).setAppTheme(ReaderSettingsOptions.THEME_LIGHT);}
        activity=(MainActivity)instrument.startActivitySync(new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        long end=SystemClock.uptimeMillis()+15000;while(find(instrument.getUiAutomation().getRootInActiveWindow(),"常规设置")==null&&SystemClock.uptimeMillis()<end){instrument.waitForIdleSync();Thread.sleep(50);}assertNotNull(find(instrument.getUiAutomation().getRootInActiveWindow(),"常规设置"));
    }
    @After public void close()throws Exception{if(activity!=null){
        instrument.runOnMainSync(()->activity.finish());
        // finish() returns before onDestroy closes SQLite. The next test may
        // delete its disposable database only after the old owner is gone.
        long end=SystemClock.uptimeMillis()+10000;
        while(!activity.isDestroyed()&&SystemClock.uptimeMillis()<end){instrument.waitForIdleSync();Thread.sleep(40);}
        assertTrue("Previous activity must release its database",activity.isDestroyed());
        instrument.waitForIdleSync();
    }}
    @Test public void librarySettingsAndCustomDialogsShareThemeAndReachableActions()throws Exception{
        launch();screenshot("modern-library-light.png");
        invoke("showEditBookDialog",new Class<?>[]{Book.class},book);screenshot("modern-edit-light.png");click("取消");
        invoke("showDeleteBookDialog",new Class<?>[]{Book.class},book);screenshot("modern-delete-light.png");click("取消");
        click("常规设置");screenshot("modern-settings-general.png");click("阅读");screenshot("modern-settings-reading.png");click("同步");screenshot("modern-settings-sync.png");
        invoke("showSyncDevices",new Class<?>[]{String.class},"测试设备");screenshot("modern-devices-light.png");click("关闭");
        invoke("setAppTheme",new Class<?>[]{int.class},ReaderSettingsOptions.THEME_DARK);invoke("showLibrary",new Class<?>[]{});screenshot("modern-library-dark.png");
        invoke("showEditBookDialog",new Class<?>[]{Book.class},book);screenshot("modern-edit-dark.png");click("取消");
        invoke("showDeleteBookDialog",new Class<?>[]{Book.class},book);screenshot("modern-delete-dark.png");click("取消");
    }
    @Test public void txtToolbarsFitOneTopRowAndKeepThemeAndProgressReachable()throws Exception{
        launch();invoke("openBook",new Class<?>[]{Book.class},book);
        // Reading may prepare its layout asynchronously before menus can be revealed.
        long end=SystemClock.uptimeMillis()+15000;View[] top={null};
        while(top[0]==null&&SystemClock.uptimeMillis()<end){instrument.runOnMainSync(()->{try{java.lang.reflect.Field field=MainActivity.class.getDeclaredField("readerTopBar");field.setAccessible(true);top[0]=(View)field.get(activity);}catch(Exception error){throw new AssertionError(error);}});Thread.sleep(40);}
        assertNotNull(top[0]);
        invoke("showReaderMenus", new Class<?>[]{});
        View bottom = readerView("readerBottomBar");
        click("调整阅读进度");
        screenshot("modern-txt-toolbar.png");
        instrument.runOnMainSync(() -> {
            int widthAt360Dp = View.MeasureSpec.makeMeasureSpec(UiKit.dp(context, 336), View.MeasureSpec.EXACTLY);
            top[0].measure(widthAt360Dp, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            assertEquals("The top bar should fit in one row on a 360dp phone",
                    UiKit.dp(context, 48) + top[0].getPaddingTop() + top[0].getPaddingBottom(),
                    top[0].getMeasuredHeight());
            top[0].requestLayout();
            assertIcons(top[0]);
            assertIcons(bottom);
            assertNull(findControl(top[0], "切换到深色主题"));
            assertNotNull(findControl(bottom, "切换到深色主题"));
            assertNotNull(findControl(bottom, "前进 0.01%"));
        });
        click("切换到深色主题");
        assertNotNull(findControl(readerView("readerBottomBar"), "切换到浅色主题"));
    }

    private View readerView(String fieldName) throws ReflectiveOperationException {
        java.lang.reflect.Field field = MainActivity.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return (View) field.get(activity);
    }

    private View findControl(View view, String description) {
        if (description.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription())) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) view;
            for (int i = 0; i < parent.getChildCount(); i++) {
                View found = findControl(parent.getChildAt(i), description);
                if (found != null) return found;
            }
        }
        return null;
    }
    @Test public void txtSearchShowsEachContextOnceWithItsPositionAndAllHighlights() throws Exception {
        launch("x".repeat(12) + "12 12" + "x".repeat(63) + "12" + "x".repeat(18));
        invoke("openBook", new Class<?>[]{Book.class}, book);
        invoke("openSearchPage", new Class<?>[]{});
        ViewGroup root = activity.findViewById(android.R.id.content);
        EditText input = findView(root, EditText.class);
        ScrollView results = findView(root, ScrollView.class);
        assertNotNull(input);
        assertNotNull(results);
        ViewGroup rows = searchRows(results);
        instrument.runOnMainSync(() -> {
            ViewGroup inputRow = (ViewGroup) input.getParent();
            int index = inputRow.indexOfChild(input);
            assertEquals(2, inputRow.getChildCount() - index - 1);
            View current = inputRow.getChildAt(index + 1);
            View start = inputRow.getChildAt(index + 2);
            assertTrue(current instanceof ImageButton);
            assertTrue(start instanceof ImageButton);
            assertEquals("从当前页面开始搜索", current.getContentDescription());
            assertEquals("从头开始搜索", start.getContentDescription());
            assertTrue(current.getLeft() >= input.getRight());
            assertTrue(start.getLeft() >= current.getRight());
            book.offset = 60;
            input.setText("12");
        });
        click("从当前页面开始搜索");
        awaitSearchRows(rows, 1);
        instrument.runOnMainSync(() -> assertTrue(
                ((TextView) rows.getChildAt(0)).getText().toString().startsWith("80.00%  ")));

        click("从头开始搜索");
        awaitSearchRows(rows, 2);
        instrument.runOnMainSync(() -> {
            assertEquals(2, rows.getChildCount());
            Spanned first = (Spanned) ((TextView) rows.getChildAt(0)).getText();
            assertTrue(first.toString().startsWith("12.00%  "));
            BackgroundColorSpan[] highlights = first.getSpans(
                    0, first.length(), BackgroundColorSpan.class);
            assertEquals(2, highlights.length);
            for (BackgroundColorSpan span : highlights) {
                assertTrue(first.getSpanStart(span) >= "12.00%  ".length());
                assertEquals("12", first.subSequence(first.getSpanStart(span),
                        first.getSpanEnd(span)).toString());
            }
            TextView second = (TextView) rows.getChildAt(1);
            assertTrue(second.getText().toString().startsWith("80.00%  "));
            assertTrue(rows.getChildAt(0).performClick());
            assertEquals(12, book.offset);
        });
    }

    private void awaitSearchRows(ViewGroup rows, int expected) throws InterruptedException {
        int[] count = {0};
        long deadline = SystemClock.uptimeMillis() + 10000;
        do {
            instrument.runOnMainSync(() ->
                    count[0] = rows.isLayoutRequested() ? -1 : rows.getChildCount());
            if (count[0] == expected) return;
            Thread.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        assertEquals(expected, count[0]);
    }

    @Test public void txtSearchKeepsTheWrapActionAtTheListEndAndFloatsTheCount() throws Exception {
        String passage = "界面检查 " + "x".repeat(60) + "\n";
        launch(passage.repeat(225));
        invoke("openBook", new Class<?>[]{Book.class}, book);
        invoke("openSearchPage", new Class<?>[]{});
        ViewGroup root = activity.findViewById(android.R.id.content);
        EditText input = findView(root, EditText.class);
        ScrollView scroll = findView(root, ScrollView.class);
        assertNotNull(input);
        assertNotNull(scroll);
        ViewGroup list = (ViewGroup) scroll.getChildAt(0);
        ViewGroup rows = searchRows(scroll);
        View footer = list.getChildAt(list.getChildCount() - 1);
        TextView summary = (TextView) ((ViewGroup) scroll.getParent()).getChildAt(1);
        instrument.runOnMainSync(() -> {
            book.offset = 10L * passage.getBytes(StandardCharsets.UTF_8).length;
            input.setText("界面检查");
            assertEquals(View.GONE, summary.getVisibility());
        });

        click("从当前页面开始搜索");
        awaitSearchRows(rows, 200);
        instrument.runOnMainSync(() -> {
            assertEquals("已找到200条记录，下滑继续", summary.getText().toString());
            assertEquals(scroll.getBottom(), summary.getBottom());
            assertEquals(View.GONE, footer.getVisibility());
            scroll.scrollTo(0, list.getHeight());
        });

        awaitSearchRows(rows, 215);
        instrument.runOnMainSync(() -> {
            assertEquals("已经到底，找到215条结果", summary.getText().toString());
            assertFalse("The remaining results should precede the footer",
                    footer.getGlobalVisibleRect(new Rect()));
            scroll.scrollTo(0, list.getHeight());
        });
        instrument.runOnMainSync(() -> {
            Rect actionBounds = new Rect();
            Rect statusBounds = new Rect();
            assertTrue(footer.getGlobalVisibleRect(actionBounds));
            assertTrue(summary.getGlobalVisibleRect(statusBounds));
            assertTrue("The floating panel should leave the action fully visible",
                    actionBounds.bottom <= statusBounds.top);
        });

        click("从开头继续搜索");
        awaitSearchRows(rows, 225);
        instrument.runOnMainSync(() -> {
            assertEquals(View.GONE, footer.getVisibility());
            assertEquals("已经到底，找到225条结果", summary.getText().toString());
            TextView firstWrapped = (TextView) rows.getChildAt(215);
            assertTrue(firstWrapped.getText().toString().startsWith("0.00%  "));
        });
    }

    private static ViewGroup searchRows(ScrollView scroll) {
        return (ViewGroup) ((ViewGroup) scroll.getChildAt(0)).getChildAt(0);
    }

    @Test public void txtSearchRestoresTheScrolledResultAfterTurningPagesAndGoingBack() throws Exception {
        String passage = "界面检查 " + "x".repeat(75) + "\n";
        launch(passage.repeat(80));
        instrument.runOnMainSync(() -> book.pageMode = true);
        invoke("openBook", new Class<?>[]{Book.class}, book);
        invoke("openSearchPage", new Class<?>[]{});
        ViewGroup root = activity.findViewById(android.R.id.content);
        EditText input = findView(root, EditText.class);
        ScrollView scroll = findView(root, ScrollView.class);
        assertNotNull(input);
        assertNotNull(scroll);
        instrument.runOnMainSync(() -> input.setText("界面检查"));
        click("从头开始搜索");
        ViewGroup rows = searchRows(scroll);
        awaitSearchRows(rows, 80);
        TextView selected = (TextView) rows.getChildAt(35);
        int[] previousScrollY = new int[1];
        int[] previousLocation = new int[2];
        instrument.runOnMainSync(() -> {
            scroll.scrollTo(0, selected.getTop() - UiKit.dp(context, 24));
            previousScrollY[0] = scroll.getScrollY();
            selected.getLocationOnScreen(previousLocation);
        });
        assertTrue(previousScrollY[0] > 0);
        String selectedLabel = selected.getText().toString();
        tapView(selected);
        assertFalse(scroll.isAttachedToWindow());

        java.lang.reflect.Field field = MainActivity.class.getDeclaredField("readerPageWindow");
        field.setAccessible(true);
        ReaderPageWindow readerPages = (ReaderPageWindow) field.get(activity);
        boolean[] ready = {false};
        long deadline = SystemClock.uptimeMillis() + 10000;
        while (!ready[0] && SystemClock.uptimeMillis() < deadline) {
            instrument.runOnMainSync(() ->
                    ready[0] = readerPages.pagesBefore() > 0 && readerPages.pagesAfter() > 0);
            if (!ready[0]) Thread.sleep(40);
        }
        assertTrue("The preview should be ready to turn pages", ready[0]);
        long selectedPage = book.offset;
        invoke("performPageForward", new Class<?>[]{});
        assertTrue(book.offset > selectedPage);
        invoke("performPageBackward", new Class<?>[]{});
        assertEquals(selectedPage, book.offset);
        swipeBackFromReaderEdge(readerView("readerScroll"));

        ScrollView restored = findView(root, ScrollView.class);
        assertNotNull(restored);
        assertNotSame(scroll, restored);
        ViewGroup restoredRows = searchRows(restored);
        awaitSearchRows(restoredRows, 80);
        instrument.runOnMainSync(() -> {
            TextView sameResult = (TextView) restoredRows.getChildAt(35);
            assertEquals(selectedLabel, sameResult.getText().toString());
            assertEquals(previousScrollY[0], restored.getScrollY());
            int[] location = new int[2];
            sameResult.getLocationOnScreen(location);
            assertEquals(previousLocation[1], location[1]);
            restored.scrollBy(0, UiKit.dp(context, 100));
            assertTrue(restored.getScrollY() > previousScrollY[0]);
        });
        click("从头开始搜索");
        awaitSearchRows(restoredRows, 80);
        instrument.runOnMainSync(() -> assertEquals(0, restored.getScrollY()));
    }

    private void swipeBackFromReaderEdge(View reader) throws InterruptedException {
        int[] origin = new int[2];
        instrument.runOnMainSync(() -> reader.getLocationOnScreen(origin));
        float x = origin[0] + UiKit.dp(context, 3);
        float y = origin[1] + reader.getHeight() * .45f;
        float distance = reader.getWidth() * .55f;
        long down = SystemClock.uptimeMillis();
        pointer(down, android.view.MotionEvent.ACTION_DOWN, x, y);
        for (int step = 1; step <= 12; step++) {
            Thread.sleep(16);
            pointer(down, android.view.MotionEvent.ACTION_MOVE, x + distance * step / 12, y);
        }
        pointer(down, android.view.MotionEvent.ACTION_UP, x + distance, y);
        instrument.waitForIdleSync();
    }

    @Test public void txtSearchResultsResizeWhenTheSystemKeyboardIsDismissed() throws Exception {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 30);
        launch();
        invoke("openBook", new Class<?>[]{Book.class}, book);
        invoke("openSearchPage", new Class<?>[]{});
        ViewGroup root = activity.findViewById(android.R.id.content);
        EditText input = findView(root, EditText.class);
        ScrollView results = findView(root, ScrollView.class);
        assertNotNull(input);
        assertNotNull(results);
        int fullHeight = awaitSearchViewport(results, false, false);
        tapView(input);
        instrument.runOnMainSync(() -> input.setText("界面检查"));
        awaitSearchViewport(results, true, false);
        click("从当前页面开始搜索");
        assertEquals(fullHeight, awaitSearchViewport(results, false, true));

        tapView(input);
        assertTrue("Results should fit above the keyboard",
                awaitSearchViewport(results, true, true) < fullHeight);
        click("从头开始搜索");
        assertEquals(fullHeight, awaitSearchViewport(results, false, true));

        tapView(input);
        awaitSearchViewport(results, true, true);
        instrument.runOnMainSync(() -> input.onEditorAction(EditorInfo.IME_ACTION_SEARCH));
        assertEquals(fullHeight, awaitSearchViewport(results, false, true));

        tapView(input);
        awaitSearchViewport(results, true, true);
        instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        int restoredHeight = awaitSearchViewport(results, false, true);
        assertEquals("The same results should fill the available space again", fullHeight, restoredHeight);
        assertEquals("界面检查", input.getText().toString());
        assertTrue(results.isAttachedToWindow());
    }

    @Test public void txtResultListTapsDismissKeyboardBeforeOpeningAResult()
            throws Exception {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 30);
        launch("界面检查 " + "x".repeat(85) + " 界面检查");
        invoke("openBook", new Class<?>[]{Book.class}, book);
        invoke("showReaderMenusImmediately", new Class<?>[]{});
        View initialViewport = readerView("readerRoot");
        View initialToolbar = readerView("readerBottomBar");
        int[] full = awaitReaderViewport(initialViewport, initialToolbar, 0, 0);
        click("搜索当前书籍");

        ViewGroup content = activity.findViewById(android.R.id.content);
        EditText input = findView(content, EditText.class);
        ScrollView results = findView(content, ScrollView.class);
        assertNotNull(input);
        assertNotNull(results);
        tapView(input);
        instrument.runOnMainSync(() -> input.setText("界面检查"));
        awaitSearchViewport(results, true, false);
        click("从当前页面开始搜索");
        int searchHeight = awaitSearchViewport(results, false, true);
        View row = searchRows(results).getChildAt(0);

        tapView(input);
        awaitSearchViewport(results, true, true);
        int[] location = new int[2];
        instrument.runOnMainSync(() -> {
            int blankY = results.getHeight() - UiKit.dp(context, 8);
            assertTrue(results.getChildAt(0).getBottom() - results.getScrollY() < blankY);
            results.getLocationOnScreen(location);
            location[0] += results.getWidth() / 2;
            location[1] += blankY;
        });
        tapAt(location[0], location[1]);
        assertEquals(searchHeight, awaitSearchViewport(results, false, true));

        tapView(input);
        awaitSearchViewport(results, true, true);
        tapView(row);
        assertEquals(searchHeight, awaitSearchViewport(results, false, true));
        assertSame(initialViewport, readerView("readerRoot"));
        assertTrue(results.isAttachedToWindow());

        tapView(row);
        View previewViewport = readerView("readerRoot");
        assertNotSame(initialViewport, previewViewport);
        assertFalse(results.isAttachedToWindow());
        awaitReaderViewport(previewViewport, readerView("readerBottomBar"), full[0], full[1]);
        instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        instrument.waitForIdleSync();
        ScrollView restoredResults = findView(content, ScrollView.class);
        assertNotNull(restoredResults);
        awaitSearchViewport(restoredResults, false, true);
    }

    private void tapView(View view) {
        int[] location = new int[2];
        instrument.runOnMainSync(() -> {
            view.getLocationOnScreen(location);
            location[0] += view.getWidth() / 2;
            location[1] += view.getHeight() / 2;
        });
        tapAt(location[0], location[1]);
    }

    private void tapAt(int x, int y) {
        long down = SystemClock.uptimeMillis();
        pointer(down, android.view.MotionEvent.ACTION_DOWN, x, y);
        pointer(down, android.view.MotionEvent.ACTION_UP, x, y);
        instrument.waitForIdleSync();
    }

    private int[] awaitReaderViewport(View viewport, View toolbar, int height, int bottom)
            throws InterruptedException {
        int[] dimensions = new int[3];
        long deadline = SystemClock.uptimeMillis() + 10000;
        while (SystemClock.uptimeMillis() < deadline) {
            instrument.runOnMainSync(() -> {
                WindowInsets insets = viewport.getRootWindowInsets();
                if (insets == null || insets.isVisible(WindowInsets.Type.ime())) return;
                dimensions[0] = viewport.getHeight();
                dimensions[1] = toolbar.getBottom();
                dimensions[2] = ((ViewGroup) viewport).getChildAt(0).getHeight();
            });
            if (dimensions[0] > 0 && dimensions[1] > 0 && dimensions[2] > 0
                    && (height == 0 || (dimensions[0] == height && dimensions[1] == bottom
                    && dimensions[2] >= height - UiKit.dp(context, 80)))) return dimensions;
            Thread.sleep(40);
        }
        fail("Reader height, toolbar bottom and text viewport: " + Arrays.toString(dimensions)
                + ". Expected full height and toolbar bottom: " + height + ", " + bottom);
        return dimensions;
    }

    private int awaitSearchViewport(ScrollView results, boolean keyboard, boolean hasResults)
            throws InterruptedException {
        long deadline = SystemClock.uptimeMillis() + 10000;
        int[] measurement = new int[4];
        while (SystemClock.uptimeMillis() < deadline) {
            instrument.runOnMainSync(() -> {
                WindowInsets insets = results.getRootWindowInsets();
                if (insets == null) return;
                int bottomInsets = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime();
                int[] origin = new int[2];
                results.getLocationOnScreen(origin);
                measurement[0] = results.getHeight();
                measurement[1] = origin[1] + measurement[0];
                measurement[2] = activity.getWindowManager().getCurrentWindowMetrics().getBounds().bottom
                        - insets.getInsets(bottomInsets).bottom - UiKit.dp(context, 12);
                measurement[3] = insets.isVisible(WindowInsets.Type.ime()) == keyboard
                        && (!hasResults || searchRows(results).getChildCount() > 0) ? 1 : 0;
            });
            if (measurement[3] == 1 && measurement[0] > 0
                    && Math.abs(measurement[1] - measurement[2]) <= 1) return measurement[0];
            Thread.sleep(40);
        }
        fail("Search viewport did not fit the window with keyboard " + keyboard
                + ". Height, bottom, expected bottom and readiness: " + Arrays.toString(measurement));
        return 0;
    }

    private static <T extends View> T findView(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) view;
            for (int i = 0; i < parent.getChildCount(); i++) {
                T found = findView(parent.getChildAt(i), type);
                if (found != null) return found;
            }
        }
        return null;
    }
    @Test public void realImportDuplicateSwipeEditAndLongPressDeleteCompleteLibraryFlow()throws Exception{
        launch();File input=new File(context.getCacheDir(),"书架流程.txt");try(FileOutputStream out=new FileOutputStream(input)){out.write("独立书架流程：导入、去重、改名和删除。\n".repeat(200).getBytes(StandardCharsets.UTF_8));}
        try{
            invoke("addBooksFromUris",new Class<?>[]{java.util.List.class},java.util.Collections.singletonList(android.net.Uri.fromFile(input)));
            waitLibrary(2);Book imported=null;for(Book b:libraryBooks())if(b.id!=book.id)imported=b;assertNotNull(imported);final Book selected=imported;
            byte[] original=java.nio.file.Files.readAllBytes(input.toPath());File copy=new File(imported.path);assertArrayEquals(original,java.nio.file.Files.readAllBytes(copy.toPath()));
            invoke("addBooksFromUris",new Class<?>[]{java.util.List.class},java.util.Collections.singletonList(android.net.Uri.fromFile(input)));waitLibrary(2);assertEquals(2,libraryBooks().size());
            View row=bookRow("书架流程.txt");gesture(row,false);Thread.sleep(400);assertTrue("Left swipe must remain open",row.getTranslationX()<=-UiKit.dp(context,120));Thread.sleep(450);assertTrue(row.getTranslationX()<=-UiKit.dp(context,120));
            click("编辑书籍信息");setAccessibleText("书名","书架改名");setAccessibleText("作者","流程作者");click("保存");
            long end=SystemClock.uptimeMillis()+8000;while(!"书架改名".equals(selected.title)&&SystemClock.uptimeMillis()<end){instrument.waitForIdleSync();Thread.sleep(50);}assertEquals("书架改名",selected.title);assertEquals("流程作者",selected.author);Thread.sleep(400);
            row=bookRow("书架改名");gesture(row,true);click("删除书籍");click("取消");assertEquals(2,libraryBooks().size());assertTrue(copy.isFile());
            try(LocalDatabase db=LocalDatabase.open(context,context.getSharedPreferences("xlib_reader",0))){assertTrue(db.addBookmark(imported.id,10));}
            click("删除书籍");click("删除");waitLibrary(1);assertFalse(copy.exists());assertArrayEquals(original,java.nio.file.Files.readAllBytes(input.toPath()));
            try(LocalDatabase db=LocalDatabase.open(context,context.getSharedPreferences("xlib_reader",0))){assertEquals(1,db.loadBooks().size());assertTrue(db.loadBookmarks(imported.id).isEmpty());}
        }finally{input.delete();}
    }
    @SuppressWarnings("unchecked") private java.util.List<Book> libraryBooks()throws Exception{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("books");f.setAccessible(true);return (java.util.List<Book>)f.get(activity);}
    private void waitLibrary(int count)throws Exception{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("imports");f.setAccessible(true);long end=SystemClock.uptimeMillis()+15000;while(SystemClock.uptimeMillis()<end){instrument.waitForIdleSync();if(libraryBooks().size()==count&&((BookImportController<?>)f.get(activity)).pending().isEmpty())return;Thread.sleep(50);}fail("Library import/delete did not finish");}
    private View textView(View view,String text){if(view instanceof android.widget.TextView&&text.contentEquals(((android.widget.TextView)view).getText()))return view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){View hit=textView(((ViewGroup)view).getChildAt(i),text);if(hit!=null)return hit;}return null;}
    private View bookRow(String title)throws Exception{View[] row={null};long end=SystemClock.uptimeMillis()+8000;while(row[0]==null&&SystemClock.uptimeMillis()<end){instrument.runOnMainSync(()->{View label=textView(activity.getWindow().getDecorView(),title);if(label!=null)row[0]=(View)label.getParent().getParent();});Thread.sleep(50);}assertNotNull(title,row[0]);return row[0];}
    private void setAccessibleText(String label,String value)throws Exception{long end=SystemClock.uptimeMillis()+8000;while(SystemClock.uptimeMillis()<end){AccessibilityNodeInfo input=find(instrument.getUiAutomation().getRootInActiveWindow(),label);if(input!=null){android.os.Bundle args=new android.os.Bundle();args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value);if(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args))return;}Thread.sleep(50);}fail("Missing input: "+label);}
    private void gesture(View row,boolean longPress)throws Exception{int[] origin=new int[2];instrument.runOnMainSync(()->row.getLocationOnScreen(origin));float x=origin[0]+row.getWidth()*.75f,y=origin[1]+row.getHeight()*.5f;long down=SystemClock.uptimeMillis();pointer(down,0,x,y);if(longPress)Thread.sleep(android.view.ViewConfiguration.getLongPressTimeout()+150);else for(int i=1;i<=16;i++){Thread.sleep(16);pointer(down,2,x-UiKit.dp(context,160)*i/16f,y+UiKit.dp(context,2)*i/16f);}pointer(down,1,longPress?x:x-UiKit.dp(context,160),y);instrument.waitForIdleSync();}
    private void pointer(long down,int action,float x,float y){android.view.MotionEvent event=android.view.MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0);instrument.sendPointerSync(event);event.recycle();}
    private void assertIcons(View view){if(view instanceof ImageButton&&view.getVisibility()==View.VISIBLE){assertTrue(view.getWidth()>=UiKit.dp(context,48));assertTrue(view.getHeight()>=UiKit.dp(context,48));assertNotNull(view.getContentDescription());View parent=(View)view.getParent();assertTrue(view.getLeft()>=0&&view.getRight()<=parent.getWidth());}if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)assertIcons(((ViewGroup)view).getChildAt(i));}
}
