package com.xlib.txtreader;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageButton;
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
        assertTrue(android.os.Build.MODEL.contains("sdk")||android.os.Build.FINGERPRINT.contains("generic"));
        File directory=new File(context.getFilesDir(),"books");directory.mkdirs();File source=new File(directory,"modern-ui.txt");try(FileOutputStream out=new FileOutputStream(source)){out.write("界面检查用书籍。\n".repeat(200).getBytes(StandardCharsets.UTF_8));}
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
    @Test public void txtToolbarsKeepAllIconsInsideSurfaceWith48DpTargets()throws Exception{
        launch();invoke("openBook",new Class<?>[]{Book.class},book);
        // Reading may prepare its layout asynchronously before menus can be revealed.
        long end=SystemClock.uptimeMillis()+15000;View[] top={null};
        while(top[0]==null&&SystemClock.uptimeMillis()<end){instrument.runOnMainSync(()->{try{java.lang.reflect.Field field=MainActivity.class.getDeclaredField("readerTopBar");field.setAccessible(true);top[0]=(View)field.get(activity);}catch(Exception error){throw new AssertionError(error);}});Thread.sleep(40);}
        assertNotNull(top[0]);invoke("showReaderMenus",new Class<?>[]{});screenshot("modern-txt-toolbar.png");
        instrument.runOnMainSync(()->assertIcons(top[0]));
    }
    private void assertIcons(View view){if(view instanceof ImageButton&&view.getVisibility()==View.VISIBLE){assertTrue(view.getWidth()>=UiKit.dp(context,48));assertTrue(view.getHeight()>=UiKit.dp(context,48));assertNotNull(view.getContentDescription());View parent=(View)view.getParent();assertTrue(view.getLeft()>=0&&view.getRight()<=parent.getWidth());}if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)assertIcons(((ViewGroup)view).getChildAt(i));}
}
