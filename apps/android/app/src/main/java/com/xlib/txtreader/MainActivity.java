package com.xlib.txtreader;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.Layout;
import android.text.InputFilter;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.util.TypedValue;
import android.util.Log;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import com.xlib.txtreader.BookSearchController.SearchSession;
import com.xlib.txtreader.BookSearchController.SearchResult;
import com.xlib.txtreader.ReaderCacheStore.ReaderCache;
import com.xlib.txtreader.ReaderCacheStore.ReaderCacheWrite;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int PICK_TXT_REQUEST = 1001;
    private static final int PICK_COMIC_PREVIEW_REQUEST = 1003;
    private static final String PREFS = "xlib_reader";
    private static final int THEME_LIGHT = ReaderSettingsOptions.THEME_LIGHT;
    private static final int THEME_DARK = ReaderSettingsOptions.THEME_DARK;
    private static final int SENSITIVITY_HIGH = ReaderSettingsOptions.SENSITIVITY_HIGH;
    private static final int SENSITIVITY_STANDARD = ReaderSettingsOptions.SENSITIVITY_STANDARD;
    private static final int SENSITIVITY_LOW = ReaderSettingsOptions.SENSITIVITY_LOW;
    // 128 KiB keeps local reads fast while leaving several rendered pages for prefetching.
    private static final int CACHE_SEGMENT_BYTES = 128 * 1024;
    private static final float CACHE_REFILL_RATIO = 0.10f;
    private static final int INDEX_STEP_BYTES = 64 * 1024;
    private static final int SEGMENT_CACHE_LIMIT = 6;
    private static final long READER_CACHE_WRITE_DELAY_MS = 800L;
    private static final long BOOK_PROGRESS_SAVE_DELAY_MS = 600L;
    private static final int PAGE_WINDOW_MAX_PAGES = 17;
    private static final int PAGE_WINDOW_PREFETCH_EACH_SIDE =
            ReaderPageRefillPolicy.TARGET_READY_PAGES;
    private static final int PAGE_DIRECTION_BACKWARD = ReaderPageRefillPolicy.BACKWARD;
    private static final int PAGE_DIRECTION_NONE = ReaderPageRefillPolicy.NONE;
    private static final int PAGE_DIRECTION_FORWARD = ReaderPageRefillPolicy.FORWARD;
    private static final long SEEK_PREVIEW_DELAY_MS = 220L;
    private static final int SETTINGS_GENERAL = 0;
    private static final int SETTINGS_READING = 1;
    private static final int SETTINGS_SYNC = 2;
    private static final boolean SHOW_PAGE_OFFSET_INDICATOR = false;
    private static final long SYNC_CONFIGURATION_SAVE_DELAY_MS = 700L;

    private List<Book> books;
    private LibraryController library;
    private final Set<Long> selectedBookIds = new HashSet<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService libraryExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService searchExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService tocExecutor = Executors.newSingleThreadExecutor();
    private final ReaderTaskScope readerTasks = new ReaderTaskScope();
    private final ReaderPagePaginator readerPagePaginator = new ReaderPagePaginator();
    private final Map<String, CacheSegment> segmentCache =
            new LinkedHashMap<String, CacheSegment>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CacheSegment> eldest) {
            return size() > SEGMENT_CACHE_LIMIT;
        }
    };
    private ReaderCacheStore readerCacheStore;
    private CatalogController catalog;
    private Dialog remoteJumpDialog;
    private String displayedPromptId;
    private SharedPreferences preferences;
    private LocalDatabase localDatabase;
    private ReadingPreferences readingPreferences;
    private LocalProgressStore localProgressStore;
    private SyncTokenStore syncTokenStore;
    private SyncServerConfig syncServerConfig;
    private BookHashCache bookHashCache;
    private ProgressSyncCoordinator syncCoordinator;
    private volatile SyncUiState syncUiState;
    private Book currentBook;
    private boolean managingBooks;
    private boolean loadingChunk;
    private boolean loadingBackwardSegment;
    private boolean loadingForwardSegment;
    private boolean pageAnimating;
    private boolean edgeBackCandidate;
    private boolean edgeBackTriggered;
    private boolean touchMoved;
    private boolean touchStartedWithMenusOpen;
    private boolean menuDismissTouch;
    private boolean readerMenusOpen;
    private boolean seekTracking;
    private boolean searchOpen;
    private boolean settingsOpen;
    private boolean settingsOpenedFromLibrary;
    private int currentSettingsTab = SETTINGS_GENERAL;
    private boolean catalogOpen;
    private boolean temporarySearchReading;
    private boolean suppressProgressSave;
    private boolean activityResumed;
    private volatile boolean activityDestroyed;
    private boolean autoPageDispatching;
    private boolean booksSavePending;
    private boolean storageUnavailable;
    private int autoPageSeconds = AutoPageOptions.OFF;
    private ReaderCacheWrite pendingReaderCache;
    private SearchSession searchSession;
    private float touchStartX;
    private float touchStartY;
    private float pendingSeekProgress;
    private final BookSearchController searches = new BookSearchController(searchExecutor, task -> mainHandler.post(task));
    private long cacheStackGeneration;
    private long pageLayoutGeneration;
    private CombinedCacheSnapshot currentCache;
    private CacheCombineStack currentCombineStack;
    private final ReaderPageWindow readerPageWindow =
            new ReaderPageWindow(PAGE_WINDOW_MAX_PAGES);
    private boolean loadingReaderPages;
    private boolean resettingReaderPages;
    private int preferredPageRefillDirection = PAGE_DIRECTION_NONE;
    private Bitmap currentPageSnapshot;
    private long snapshotPageOffset = -1L;
    private int snapshotScrollY = -1;
    private int snapshotWidth = -1;
    private int snapshotHeight = -1;
    private float snapshotFontSize = -1f;
    private int snapshotTheme = -1;
    private long pageStateGeneration;
    private long snapshotGeneration = -1L;
    private int fittedReaderBottomInset = -1;
    private float fittedReaderFontSize = -1f;
    private int fittedReaderVisibleHeight = -1;
    private int readerContainerHeight = -1;
    private int readerContainerWidth = -1;
    private FrameLayout readerFrame;
    private LinearLayout readerRoot;
    private AccessibleScrollView readerScroll;
    private ReaderPageTextView readerText;
    private LinearLayout libraryList;
    private TextView librarySubtitle;
    private BookImportController<Uri> imports;
    private LinearLayout readerTopBar;
    private LinearLayout readerBottomBar;
    private TextView pageIndicator;
    private Button progressButton;
    private ImageButton keepScreenOnButton;
    private ImageButton autoPageButton;
    private LinearLayout seekPanel;
    private SeekBar seekBar;
    private ScrollView settingsScroll;
    private LinearLayout settingsContent;
    private EditText focusedSettingsInput;
    private String syncEmailDraft;
    private String syncDeviceDraft;
    private String syncServerDraft;
    private String syncEmailSaveStatus;
    private String syncDeviceSaveStatus;
    private String syncServerSaveStatus;
    private String syncSettingsError;
    private Runnable pendingSyncEmailSave;
    private Runnable pendingSyncDeviceSave;
    private Runnable pendingSyncServerSave;
    private final Runnable hidePageIndicatorRunnable = () -> {
        if (pageIndicator != null) pageIndicator.animate().alpha(0f).setDuration(180L).start();
    };

    private final Runnable seekPreviewRunnable = () -> {
        if (seekTracking) {
            loadCacheWindowAtProgress(pendingSeekProgress);
        }
    };
    private final Runnable readerCacheWriteRunnable = () -> {
        ReaderCacheWrite cache = pendingReaderCache;
        pendingReaderCache = null;
        if (cache != null) writeReaderCache(cache);
    };
    private final Runnable booksSaveRunnable = () -> {
        booksSavePending = false;
        saveBooks();
    };
    private final Runnable autoPageRunnable = () -> {
        Book book = currentBook;
        long delay = ReaderRuntimePolicy.autoPageDelayMillis(autoPageSeconds,
                activityResumed, book != null, readerScroll != null,
                searchOpen, temporarySearchReading);
        if (delay == ReaderRuntimePolicy.NO_AUTO_PAGE_DELAY) {
            return;
        }
        if (ReaderRuntimePolicy.canDispatchAutoPage(pageAnimating, loadingChunk,
                suppressProgressSave, readerScroll != null)) {
            autoPageDispatching = true;
            try {
                pageForward();
            } finally {
                autoPageDispatching = false;
            }
        }
        scheduleAutoPage();
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        try {
            localDatabase = LocalDatabase.open(this, preferences);
        } catch (Exception error) {
            Log.e("XLibStorage", "Local database is unavailable");
            storageUnavailable = true;
            showStorageUnavailable();
            return;
        }
        readingPreferences = new ReadingPreferences(localDatabase);
        normalizeStoredSystemTheme();
        readerCacheStore = new ReaderCacheStore(new File(getFilesDir(), "reader-cache"));
        catalog = new CatalogController(new TocStore(localDatabase),
                new BookmarkStore(localDatabase),
                tocExecutor, task -> mainHandler.post(task));
        imports = new BookImportController<>(new File(getFilesDir(), "books"),
                new BookImportController.Source<Uri>() {
                    public String name(Uri uri) { return queryDisplayName(uri); }
                    public InputStream open(Uri uri) throws Exception { return getContentResolver().openInputStream(uri); }
                    public void validate(File file, String format) throws Exception { DocumentFormats.validate(MainActivity.this, file, format); }
                    public void validate(File file,String format,ComicArchive.Cancellation cancelled)throws Exception{DocumentFormats.validate(MainActivity.this,file,format,cancelled);}
                }, libraryExecutor, task -> mainHandler.post(task), new BookImportController.Listener() {
                    public void changed() { refreshImportLibrary(); }
                    public void publish(Book book) {
                        library.add(book);
                        if(!saveBooks()){library.withdrawUnpublished(book);throw new IllegalStateException("导入未保存");}
                        if (isAutoTocEnabled() && "txt".equals(book.format)) generateTocInBackground(book, false);
                    }
                    private String reason;
                    public void failure(String value) { reason=value; }
                    public void finished(int added, int duplicates, int failed) {
                        Toast.makeText(MainActivity.this, "已添加 " + added + " 本，重复 " + duplicates
                                + " 本，失败 " + failed + " 本"+(reason==null?"":"；"+reason), Toast.LENGTH_LONG).show();
                        reason=null;
                    }
                });
        localProgressStore = new LocalProgressStore();
        syncTokenStore = new SyncTokenStore(preferences, localDatabase);
        syncServerConfig = new SyncServerConfig(localDatabase);
        bookHashCache = new BookHashCache(localDatabase);
        SyncApiClient syncApiClient = new SyncApiClient(syncServerConfig.url());
        syncCoordinator = new ProgressSyncCoordinator(this, mainHandler,
                new ProgressSyncCoordinator.Listener() {
                    @Override public void onSyncStateChanged(SyncUiState state) {
                        syncUiState = state;
                        if (remoteJumpDialog != null && !syncCoordinator.isCurrentPrompt(displayedPromptId)) {
                            remoteJumpDialog.dismiss();
                            remoteJumpDialog = null;
                        }
                        updateProgressText();
                        if (!activityDestroyed && settingsOpen
                                && currentSettingsTab == SETTINGS_SYNC
                                && settingsContent != null
                                && (focusedSettingsInput == null
                                        || !focusedSettingsInput.hasFocus())) {
                            renderSyncSettingsForCurrentTheme();
                        }
                    }

                    @Override public void onRemoteJumpAvailable(String sessionId,
                                                                 long localBookId,
                                                                 RemoteProgressSnapshot remote) {
                        showRemoteJumpDialog(sessionId, localBookId, remote);
                    }
                }, localProgressStore, new RemoteProgressStore(localDatabase),
                bookHashCache, syncTokenStore, syncServerConfig,
                syncApiClient, getVersionName());
        syncCoordinator.start();
        library = new LibraryController(new BookStore(localDatabase), catalog, readerCacheStore,
                bookHashCache);
        books = library.books();
        loadBooks();
        localDatabase.cleanupInterruptedImports();
        showLibrary();
        if (isAutoTocEnabled()) scheduleMissingTocGeneration();
    }

    private void showStorageUnavailable() {
        TextView message = new TextView(this);
        message.setText("本地书库暂时无法打开。原有书籍和凭据未被修改，请重新启动应用后再试。");
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        message.setGravity(Gravity.CENTER);
        int padding = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 32,
                getResources().getDisplayMetrics());
        message.setPadding(padding, padding, padding, padding);
        setContentView(message);
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        if (storageUnavailable) {
            super.onPause();
            return;
        }
        disableAutoPage();
        applyKeepScreenOn(false);
        saveCurrentProgress();
        if (syncCoordinator != null) syncCoordinator.onBackground();
        flushReaderCacheWrite();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        if (storageUnavailable) return;
        if (syncCoordinator != null) syncCoordinator.onForeground();
        boolean readerAttached = readerFrame != null && readerFrame.isAttachedToWindow();
        applyKeepScreenOn(ReaderRuntimePolicy.shouldKeepScreenOn(
                readingKeepScreenOn(), readerAttached));
        scheduleAutoPage();
    }

    @Override
    protected void onDestroy() {
        activityDestroyed = true;
        if (storageUnavailable) {
            mainHandler.removeCallbacksAndMessages(null);
            readerTasks.close();
            libraryExecutor.shutdownNow();
            searches.cancel();
            searchExecutor.shutdownNow();
            tocExecutor.shutdownNow();
            if (localDatabase != null) localDatabase.close();
            super.onDestroy();
            return;
        }
        if (imports != null) imports.close();
        flushScheduledBooksSave();
        if (syncCoordinator != null) syncCoordinator.shutdown();
        mainHandler.removeCallbacksAndMessages(null);
        readerTasks.close();
        libraryExecutor.shutdownNow();
        searches.cancel();
        searchExecutor.shutdownNow();
        catalog.close();
        tocExecutor.shutdownNow();
        if (localDatabase != null) localDatabase.close();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (readerText != null && readerText.hasTextSelection()) {
            readerText.clearTextSelection();
            return;
        }
        if (catalogOpen && currentBook != null) {
            catalogOpen = false;
            showReader(currentBook);
            return;
        }
        if (temporarySearchReading && searchSession != null && currentBook != null) {
            returnToSearchPage();
            return;
        }
        if (searchOpen && currentBook != null) {
            searches.cancel();
            searchOpen = false;
            showReader(currentBook);
            return;
        }
        if (settingsOpen) {
            settingsOpen = false;
            if (settingsOpenedFromLibrary || currentBook == null) showLibrary();
            else showReader(currentBook);
            return;
        }
        if (currentBook != null) {
            saveCurrentProgress();
            cancelReaderPipelineWork();
            releasePageSnapshot();
            currentBook = null;
            if (syncCoordinator != null) syncCoordinator.closeBook();
            readerMenusOpen = false;
            showLibrary();
            return;
        }
        if (managingBooks) {
            managingBooks = false;
            selectedBookIds.clear();
            showLibrary();
            return;
        }
        super.onBackPressed();
    }

    private void showLibrary() {
        disableAutoPage();
        applyKeepScreenOn(false);
        int theme = appTheme();
        applyWindowColors(theme);

        boolean dark = isDarkTheme(theme);
        int background = backgroundColor(theme);
        int surface = dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE;
        int text = textColor(theme);
        int muted = dark ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED;
        int accent = dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT;
        int accentContainer = dark ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(background);
        root.setPadding(0, statusBarHeight() + dp(18), 0, navigationBarHeight() + dp(10));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), 0, dp(20), 0);

        LinearLayout heading = new LinearLayout(this);
        heading.setOrientation(LinearLayout.VERTICAL);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("我的书架");
        UiKit.styleTitle(title, text, 30);
        heading.addView(title);
        TextView subtitle = new TextView(this);
        subtitle.setText(books.isEmpty() ? "安静地读一本好书" : books.size() + " 本本地书籍");
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        subtitle.setTextColor(muted);
        subtitle.setPadding(0, dp(5), 0, 0);
        heading.addView(subtitle);
        librarySubtitle = subtitle;
        header.addView(heading, new LinearLayout.LayoutParams(0, dp(68), 1));

        ImageButton add = makeIconButton();
        add.setImageResource(R.drawable.ic_add_book);
        add.setContentDescription("添加书籍");
        UiKit.styleIconButton(this, add, accent, accentContainer, 16);
        add.setOnClickListener(v -> pickTxtFile());
        header.addView(add, new LinearLayout.LayoutParams(dp(48), dp(48)));

        ImageButton manage = makeIconButton();
        manage.setImageResource(managingBooks ? R.drawable.ic_done : R.drawable.ic_manage_books);
        manage.setContentDescription(managingBooks ? "完成管理" : "管理书籍");
        UiKit.styleIconButton(this, manage, accent, accentContainer, 16);
        manage.setOnClickListener(v -> {
            managingBooks = !managingBooks;
            selectedBookIds.clear();
            showLibrary();
        });
        LinearLayout.LayoutParams manageLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        manageLp.leftMargin = dp(8);
        header.addView(manage, manageLp);

        ImageButton settings = makeIconButton();
        settings.setImageResource(R.drawable.ic_settings);
        settings.setContentDescription("常规设置");
        UiKit.styleIconButton(this, settings, accent, accentContainer, 16);
        settings.setOnClickListener(v -> openSettingsPage(SETTINGS_GENERAL));
        LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        settingsLp.leftMargin = dp(8);
        header.addView(settings, settingsLp);
        root.addView(header);

        if (books.isEmpty() && imports.pending().isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(30), dp(36), dp(30), dp(36));
            UiKit.styleCard(this, empty, surface, 28, 1);

            TextView monogram = new TextView(this);
            monogram.setText(R.string.txt_badge);
            monogram.setGravity(Gravity.CENTER);
            monogram.setTextColor(accent);
            monogram.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            monogram.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            monogram.setBackground(UiKit.rounded(this, accentContainer, 22));
            empty.addView(monogram, new LinearLayout.LayoutParams(dp(72), dp(72)));

            TextView emptyTitle = new TextView(this);
            emptyTitle.setText("书架还是空的");
            emptyTitle.setGravity(Gravity.CENTER);
            emptyTitle.setPadding(0, dp(24), 0, 0);
            UiKit.styleTitle(emptyTitle, text, 21);
            empty.addView(emptyTitle);

            TextView emptyBody = new TextView(this);
            emptyBody.setText(R.string.empty_library_body);
            emptyBody.setTextColor(muted);
            emptyBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            emptyBody.setGravity(Gravity.CENTER);
            emptyBody.setPadding(0, dp(10), 0, dp(24));
            empty.addView(emptyBody);

            Button importButton = makeButton("导入第一本书");
            UiKit.styleButton(this, importButton, accent, dark ? UiKit.DARK_BACKGROUND : Color.WHITE, 18);
            importButton.setOnClickListener(v -> pickTxtFile());
            empty.addView(importButton, new LinearLayout.LayoutParams(dp(168), dp(52)));

            LinearLayout.LayoutParams emptyLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
            emptyLp.topMargin = dp(24);
            emptyLp.bottomMargin = dp(16);
            emptyLp.leftMargin = dp(20);
            emptyLp.rightMargin = dp(20);
            root.addView(empty, emptyLp);
        } else {
            LinearLayout list = new LinearLayout(this);
            libraryList = list;
            list.setOrientation(LinearLayout.VERTICAL);
            list.setPadding(0, dp(18), 0, dp(8));
            renderLibraryBooks();
            ScrollView scroll = new ScrollView(this);
            scroll.addView(list);
            root.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }

        if (managingBooks) {
            Button deleteSelected = makeButton("删除所选 " + selectedBookIds.size());
            UiKit.styleButton(this, deleteSelected,
                    dark ? Color.rgb(86, 37, 38) : Color.rgb(255, 226, 225),
                    dark ? Color.rgb(255, 180, 178) : Color.rgb(150, 24, 27), 18);
            deleteSelected.setEnabled(!selectedBookIds.isEmpty());
            deleteSelected.setOnClickListener(v -> deleteSelectedBooks());
            LinearLayout.LayoutParams deleteLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
            deleteLp.leftMargin = dp(20);
            deleteLp.rightMargin = dp(20);
            root.addView(deleteSelected, deleteLp);
        }

        TextView version = new TextView(this);
        version.setText(getVersionText());
        version.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        version.setTextColor(muted);
        version.setGravity(Gravity.START);
        version.setPadding(dp(20), dp(8), dp(20), 0);
        root.addView(version, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));

        setContentView(root);
    }

    private void renderLibraryBooks() {
        if (libraryList == null) return;
        libraryList.removeAllViews();
        Set<Long> shown = new HashSet<>();
        int unfinished = 0;
        for (PendingBookImport entry : imports.pending()) {
            if (entry.canOpen() && books.contains(entry.book)) {
                libraryList.addView(makeBookRow(entry.book));
                shown.add(entry.book.id);
            } else {
                if (entry.isPending()) unfinished++;
                libraryList.addView(makePendingImportRow(entry));
            }
        }
        for (Book book : books) {
            if (!shown.contains(book.id)) libraryList.addView(makeBookRow(book));
        }
        if (librarySubtitle != null) {
            librarySubtitle.setText(books.size() + " 本本地书籍"
                    + (unfinished > 0 ? " · " + unfinished + " 本待完成导入" : ""));
        }
    }

    private View makePendingImportRow(PendingBookImport entry) {
        boolean dark = isDarkTheme(appTheme());
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(18), dp(24), dp(18), dp(24));
        UiKit.styleCard(this, row, dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE, 22, 1);
        TextView title = new TextView(this);
        title.setText(entry.title);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        UiKit.styleTitle(title, textColor(appTheme()), 18);
        row.addView(title);
        TextView status = new TextView(this);
        status.setText(entry.statusText());
        status.setTextColor(dark ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        status.setPadding(0, dp(8), 0, 0);
        row.addView(status);
        row.setAlpha(0.55f);
        row.setEnabled(false);
        row.setClickable(false);
        row.setLongClickable(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        row.setLayoutParams(lp);
        return row;
    }

    private void refreshImportLibrary() {
        if (activityDestroyed || currentBook != null || settingsOpen || searchOpen || catalogOpen) return;
        if (libraryList != null && libraryList.isAttachedToWindow()) renderLibraryBooks();
        else showLibrary();
    }

    private View makeBookRow(Book book) {
        int cardCornerRadius = 22;
        boolean dark = isDarkTheme(appTheme());
        int surface = dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE;
        int textColor = dark ? UiKit.DARK_TEXT : UiKit.LIGHT_TEXT;
        int muted = dark ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED;
        int accent = dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT;
        int accentContainer = dark ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER;

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(13), dp(2), dp(13));
        row.setBackground(UiKit.interactive(this, surface, cardCornerRadius,
                UiKit.withAlpha(accent, 28)));
        row.setElevation(dp(1));
        row.setClipToOutline(true);

        if (managingBooks) {
            CheckBox checkBox = new CheckBox(this);
            checkBox.setChecked(selectedBookIds.contains(book.id));
            checkBox.setOnClickListener(v -> toggleBookSelection(book));
            row.addView(checkBox, new LinearLayout.LayoutParams(dp(48), dp(52)));
        }

        TextView badge = new TextView(this);
        badge.setText(book.format.toUpperCase(Locale.ROOT));
        badge.setGravity(Gravity.CENTER);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        badge.setTextColor(accent);
        badge.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        badge.setBackground(UiKit.rounded(this, accentContainer, 12));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(58), dp(82));
        badgeLp.rightMargin = dp(14);
        if("cbz".equals(book.format)||"cbr".equals(book.format)||"kindle".equals(book.format)) {
            android.widget.ImageView cover=new android.widget.ImageView(this);cover.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);cover.setContentDescription("书籍封面");cover.setBackground(badge.getBackground());cover.setClipToOutline(true);
            android.widget.FrameLayout frame=new android.widget.FrameLayout(this);frame.addView(badge,new android.widget.FrameLayout.LayoutParams(-1,-1));frame.addView(cover,new android.widget.FrameLayout.LayoutParams(-1,-1));row.addView(frame,badgeLp);
            libraryExecutor.execute(()->{try{android.graphics.Bitmap image="kindle".equals(book.format)?KindleCoverCache.load(this,book):ComicCoverCache.load(this,book);mainHandler.post(()->{if(activityDestroyed||!cover.isAttachedToWindow())image.recycle();else cover.setImageBitmap(image);});}catch(Exception ignored){/* The format badge remains available if the original/cache is unavailable. */}});
        }else row.addView(badge, badgeLp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(shortBookTitle(book.title));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(textColor);
        texts.addView(title);

        LinearLayout metaRow = new LinearLayout(this);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        metaRow.setPadding(0, dp(5), 0, 0);

        TextView meta = new TextView(this);
        meta.setText(bookAuthor(book));
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        meta.setTextColor(muted);
        metaRow.addView(meta, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        texts.addView(metaRow);

        TextView updated = new TextView(this);
        updated.setText(String.format(Locale.getDefault(), "%s · %.2f%%",
                relativeReadTime(book.updatedAt), book.progress * 100f));
        updated.setSingleLine(true);
        updated.setEllipsize(TextUtils.TruncateAt.END);
        updated.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        updated.setTextColor(muted);
        updated.setPadding(0, dp(7), 0, 0);
        texts.addView(updated);

        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        row.setOnClickListener(v -> {
            if (managingBooks) {
                toggleBookSelection(book);
            } else {
                openBook(book);
            }
        });
        if (managingBooks) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(12);
            row.setLayoutParams(lp);
            return row;
        }

        int actionWidth = dp(64);
        int actionMenuWidth = actionWidth * 2;
        int actionText = Color.WHITE;
        int moreBackground = dark ? Color.rgb(78, 91, 105) : Color.rgb(112, 130, 149);
        int deleteBackground = dark ? Color.rgb(164, 58, 62) : Color.rgb(222, 72, 79);

        ImageButton longPressDelete = makeIconButton();
        longPressDelete.setImageResource(R.drawable.ic_delete);
        longPressDelete.setContentDescription("删除书籍");
        UiKit.styleIconButton(this, longPressDelete, actionText, deleteBackground, 14);
        longPressDelete.setOnClickListener(v -> showDeleteBookDialog(book));
        longPressDelete.setVisibility(View.GONE);
        LinearLayout.LayoutParams longPressDeleteLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        longPressDeleteLp.leftMargin = dp(12);
        longPressDeleteLp.rightMargin = dp(12);
        row.addView(longPressDelete, longPressDeleteLp);

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

        ImageButton more = makeIconButton();
        more.setImageResource(R.drawable.ic_more);
        more.setContentDescription("编辑书籍信息");
        UiKit.styleIconButton(this, more, actionText, moreBackground, cardCornerRadius);
        more.setOnClickListener(v -> showEditBookDialog(book));
        actions.addView(more, new LinearLayout.LayoutParams(actionWidth,
                ViewGroup.LayoutParams.MATCH_PARENT));

        ImageButton delete = makeIconButton();
        delete.setImageResource(R.drawable.ic_delete);
        delete.setContentDescription("删除书籍");
        UiKit.styleIconButton(this, delete, actionText, deleteBackground, cardCornerRadius);
        delete.setOnClickListener(v -> showDeleteBookDialog(book));
        actions.addView(delete, new LinearLayout.LayoutParams(actionWidth,
                ViewGroup.LayoutParams.MATCH_PARENT));
        actions.setVisibility(View.INVISIBLE);

        FrameLayout container = new FrameLayout(this);
        FrameLayout.LayoutParams actionsLp = new FrameLayout.LayoutParams(
                actionMenuWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        container.addView(actions, actionsLp);
        container.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new BookRowGestures(row, actions, longPressDelete, actionMenuWidth);

        LinearLayout.LayoutParams containerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        containerLp.bottomMargin = dp(12);
        container.setLayoutParams(containerLp);
        return container;
    }

    private void toggleBookSelection(Book book) {
        if (selectedBookIds.contains(book.id)) {
            selectedBookIds.remove(book.id);
        } else {
            selectedBookIds.add(book.id);
        }
        showLibrary();
    }

    private String shortBookTitle(String title) {
        if (title == null) return "";
        int count = title.codePointCount(0, title.length());
        if (count <= 10) return title;
        return title.substring(0, title.offsetByCodePoints(0, 10)) + "…";
    }

    private String defaultBookName(Book book) {
        return originalTxtFileName(book);
    }

    private String originalTxtFileName(Book book) {
        if (!TextUtils.isEmpty(book.sourceName)) return book.sourceName;
        String storedName = new File(book.path).getName();
        int separator = storedName.indexOf('-');
        if (separator > 0 && separator + 1 < storedName.length()) {
            storedName = storedName.substring(separator + 1);
        }
        return TextUtils.isEmpty(storedName) ? "未命名.txt" : storedName;
    }

    private String bookAuthor(Book book) {
        return TextUtils.isEmpty(book.author) ? "佚名" : book.author;
    }

    private String editableBookAuthor(Book book) {
        return TextUtils.isEmpty(book.author) ? originalTxtFileName(book) : book.author;
    }

    private String relativeReadTime(long timestamp) {
        if (timestamp <= 0L) return "暂无阅读记录";
        long hours = Math.max(1L, (System.currentTimeMillis() - timestamp) / (60L * 60L * 1000L));
        return hours < 24L ? hours + "小时前" : (hours / 24L) + "天前";
    }

    private void showRemoteJumpDialog(String sessionId, long localBookId,
                                      RemoteProgressSnapshot remote) {
        Book book = currentBook;
        if (book == null || book.id != localBookId || temporarySearchReading
                || activityDestroyed || !syncCoordinator.isCurrentPrompt(sessionId)) {
            if (syncCoordinator != null) syncCoordinator.onJumpDeclined(sessionId);
            return;
        }
        String message = String.format(Locale.getDefault(), "当前阅读进度 %.2f%%\n",
                SyncRules.progress(book.offset, book.fileSize) * 100d)
                + "是否跳转到在“" + remote.sourceDeviceName + "”阅读的最新进度？\n"
                + "位置：" + String.format(Locale.getDefault(), "%,d", remote.offset)
                + "（" + String.format(Locale.getDefault(), "%.2f%%",
                        SyncRules.progress(remote.offset, remote.fileSize) * 100d)
                + "）\n进度于" + remoteProgressRelativeTime(remote.readAtMs) + "保存。";
        displayedPromptId = sessionId;
        remoteJumpDialog = showModernConfirmDialog("发现更新的阅读进度", message, "暂不跳转", "跳转", false,
                () -> syncCoordinator.onJumpDeclined(sessionId), () -> {
                    if (currentBook == null || currentBook.id != localBookId
                            || !syncCoordinator.isCurrentPrompt(sessionId)) {
                        syncCoordinator.onJumpDeclined(sessionId);
                        return;
                    }
                    applyFormalProgress(currentBook, remote.offset, remote.readAtMs);
                    saveBooks();
                    syncCoordinator.onRemoteJumpApplied(sessionId, remote.fileSize,
                            remote.offset, remote.readAtMs);
                    showReader(currentBook);
                });
    }

    private Dialog showModernConfirmDialog(String title, String message, String negative,
                                         String positive, boolean destructive, Runnable onNegative,
                                         Runnable onPositive) {
        int theme = appTheme();
        boolean dark = isDarkTheme(theme);
        int surface = dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE;
        int text = textColor(theme);
        int muted = dark ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED;
        int accent = dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT;
        int destructiveContainer = dark ? Color.rgb(86, 37, 38) : Color.rgb(255, 226, 225);
        int destructiveText = dark ? Color.rgb(255, 180, 178) : Color.rgb(150, 24, 27);
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(22), dp(20), dp(22), dp(14));
        UiKit.styleCard(this, card, surface, UiKit.DIALOG_RADIUS, 8);
        TextView heading = new TextView(this);
        UiKit.styleTitle(heading, text, 22);
        heading.setText(title);
        card.addView(heading);
        TextView body = new TextView(this);
        body.setText(message);
        body.setTextColor(muted);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        body.setLineSpacing(dp(3), 1f);
        body.setPadding(0, dp(10), 0, dp(12));
        card.addView(body);
        LinearLayout actions = new AdaptiveRow(this);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button cancel = makeButton(negative);
        UiKit.styleButton(this, cancel, Color.TRANSPARENT, muted, 14);
        cancel.setOnClickListener(v -> { if (onNegative != null) onNegative.run(); dialog.dismiss(); });
        Button confirm = makeButton(positive);
        UiKit.styleButton(this, confirm, destructive ? destructiveContainer
                        : (dark ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER),
                destructive ? destructiveText : accent, 14);
        confirm.setOnClickListener(v -> { if (onPositive != null) onPositive.run(); dialog.dismiss(); });
        actions.addView(cancel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        LinearLayout.LayoutParams confirmLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
        confirmLp.leftMargin = dp(6);
        actions.addView(confirm, confirmLp);
        card.addView(actions);
        AppDialogs.customContent(dialog,card);
        dialog.setOnCancelListener(ignored -> { if (onNegative != null) onNegative.run(); });
        AppDialogs.showCustom(dialog);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            AppDialogs.window(dialog);
        }
        return dialog;
    }

    private String remoteProgressRelativeTime(long timestamp) {
        long elapsed = Math.max(0L, System.currentTimeMillis() - timestamp);
        long minutes = elapsed / 60_000L;
        if (minutes < 1L) return "刚刚";
        long days = minutes / (24L * 60L);
        long hours = (minutes / 60L) % 24L;
        long remainingMinutes = minutes % 60L;
        StringBuilder result = new StringBuilder();
        if (days > 0L) result.append(days).append("天");
        if (hours > 0L) result.append(hours).append("小时");
        if (remainingMinutes > 0L || result.length() == 0) {
            result.append(remainingMinutes).append("分钟");
        }
        return result.append("前").toString();
    }

    private void showEditBookDialog(Book book) {
        int theme = appTheme();
        boolean dark = isDarkTheme(theme);
        int surface = dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE;
        int variant = dark ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT;
        int text = textColor(theme);
        int muted = dark ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED;
        int accent = dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT;
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(22), dp(20), dp(22), dp(14));
        UiKit.styleCard(this, card, surface, UiKit.DIALOG_RADIUS, 8);
        TextView heading = new TextView(this);
        heading.setText("编辑书籍信息");
        UiKit.styleTitle(heading, text, 22);
        card.addView(heading);
        EditText titleInput = new EditText(this);
        titleInput.setSingleLine(true);
        titleInput.setHint("书名");titleInput.setContentDescription("书名");
        titleInput.setText(TextUtils.isEmpty(book.title) ? defaultBookName(book) : book.title);
        titleInput.setSelection(titleInput.length());
        styleDialogInput(titleInput, text, muted, variant);
        EditText authorInput = new EditText(this);
        authorInput.setSingleLine(true);
        authorInput.setHint("作者");authorInput.setContentDescription("作者");
        authorInput.setText(editableBookAuthor(book));
        authorInput.setSelection(authorInput.length());
        styleDialogInput(authorInput, text, muted, variant);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        titleLp.topMargin = dp(14);
        card.addView(titleInput, titleLp);
        LinearLayout.LayoutParams authorLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        authorLp.topMargin = dp(8);
        card.addView(authorInput, authorLp);
        Button cloudDelete = makeButton("删除此书的云端进度");
        UiKit.styleButton(this, cloudDelete, Color.TRANSPARENT, muted, 14);
        cloudDelete.setOnClickListener(v -> {
            dialog.dismiss();
            confirmDeleteBookCloudProgress(book);
        });
        card.addView(cloudDelete, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        LinearLayout actions = new AdaptiveRow(this);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button cancel = makeButton("取消");
        UiKit.styleButton(this, cancel, Color.TRANSPARENT, muted, 14);
        cancel.setOnClickListener(v -> dialog.dismiss());
        Button save = makeButton("保存");
        UiKit.styleButton(this, save,
                dark ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER, accent, 14);
        save.setOnClickListener(v -> {
                    String title = titleInput.getText().toString().trim();
                    if (title.isEmpty()) {
                        titleInput.setError("书籍名称不能为空");
                        return;
                    }
                    String author = authorInput.getText().toString().trim();
                    library.edit(book, title, author.equals(originalTxtFileName(book)) ? "" : author);
                    saveBooks();
                    UiKit.hideKeyboard(titleInput);
                    dialog.dismiss();
                    mainHandler.postDelayed(this::showLibrary, 200L);
                });
        actions.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
        saveLp.leftMargin = dp(6);
        actions.addView(save, saveLp);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsLp.topMargin = dp(8);
        card.addView(actions, actionsLp);
        AppDialogs.customContent(dialog,card);
        AppDialogs.showCustom(dialog);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            AppDialogs.window(dialog);
        }
    }

    private void styleDialogInput(EditText input, int text, int muted, int variant) {
        UiKit.styleInput(this, input, text == UiKit.DARK_TEXT);
    }

    private void showDeleteBookDialog(Book book) {
        showModernConfirmDialog("删除书籍？",
                "将删除《" + book.title + "》及本地 TXT 文件，此操作无法撤销。",
                "取消", "删除", true, null, () -> deleteBook(book));
    }

    private void confirmDeleteBookCloudProgress(Book book) {
        showModernConfirmDialog("删除此书的云端进度？", "仅删除《" + book.title
                + "》的云端阅读进度。本地书籍、书签和阅读位置保留。"
                + "本次阅读不再上传此书，退出并重新打开后恢复同步。",
                "取消", "删除", true, null, () -> syncCoordinator.deleteBookProgress(
                        book.id, new File(book.path), result -> {
                            if (result.isSuccess()) Toast.makeText(this, "已删除此书的云端进度",
                                    Toast.LENGTH_LONG).show();
                            else showSyncActionError(result.errorCode);
                        }));
    }

    private void deleteBook(Book book) {
        removeBookData(book);
        selectedBookIds.remove(book.id);
        saveBooks();
        showLibrary();
    }

    private void removeBookData(Book book) {
        cancelReaderCacheWrite(book);
        library.delete(book);
    }

    private void deleteSelectedBooks() {
        for (Book book : new ArrayList<>(books)) {
            if (selectedBookIds.contains(book.id)) removeBookData(book);
        }
        selectedBookIds.clear();
        managingBooks = false;
        saveBooks();
        showLibrary();
    }

    private void pickTxtFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/*", "application/pdf", "application/epub+zip", "application/x-mobipocket-ebook", "application/vnd.amazon.ebook", "application/x-mobi8-ebook", "application/zip", "application/x-cbz", "application/vnd.comicbook+zip", "application/vnd.comicbook-rar", "application/x-rar-compressed", "application/octet-stream"});
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, PICK_TXT_REQUEST);
    }

    private void pickComicPreview() {
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("*/*");
        startActivityForResult(intent,PICK_COMIC_PREVIEW_REQUEST);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1002) { loadBooks(); showLibrary(); return; }
        if(requestCode==PICK_COMIC_PREVIEW_REQUEST&&resultCode==RESULT_OK&&data!=null&&data.getData()!=null){
            Intent intent=new Intent(this,ComicPreviewActivity.class);intent.setData(data.getData());
            String name=null;try{name=queryDisplayName(data.getData());}catch(Exception ignored){}
            intent.putExtra("sourceName",name);startActivity(intent);return;
        }
        if (requestCode == PICK_TXT_REQUEST && resultCode == RESULT_OK && data != null) {
            List<Uri> selected = new ArrayList<>();
            android.content.ClipData clips = data.getClipData();
            if (clips != null) {
                for (int i = 0; i < clips.getItemCount(); i++) selected.add(clips.getItemAt(i).getUri());
            } else {
                selected.add(data.getData());
            }
            try {
                addBooksFromUris(BookImportPolicy.selection(selected));
            } catch (IllegalArgumentException error) {
                Toast.makeText(this, error.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void addBooksFromUris(List<Uri> uris) {
        imports.importBooks(uris, books);
    }

    private void openBook(Book book) {
        if(!DocumentFormats.readable(book.format)){Toast.makeText(this,"此书格式暂不可阅读，已有书籍数据保留",Toast.LENGTH_LONG).show();return;}
        if (!"txt".equals(book.format)) {
            disableAutoPage();
            Intent intent = new Intent(this, ("cbz".equals(book.format)||"cbr".equals(book.format))?ComicPreviewActivity.class:DocumentReaderActivity.class);
            intent.putExtra("bookId", book.id);
            startActivityForResult(intent, 1002);
            return;
        }
        disableAutoPage();
        readerMenusOpen = false;
        currentBook = book;
        if (syncCoordinator != null) {
            syncCoordinator.openBook(book.id, new File(book.path), book.fileSize,
                    book.offset, book.updatedAt);
        }
        showReader(book);
    }

    private void showReader(Book book) {
        settingsOpen = false;
        catalogOpen = false;
        if (syncCoordinator != null) {
            syncCoordinator.setReaderActive(!temporarySearchReading, temporarySearchReading);
        }
        cancelReaderPipelineWork();
        pageLayoutGeneration++;
        currentCombineStack = null;
        currentCache = null;
        preferredPageRefillDirection = PAGE_DIRECTION_NONE;
        readerPageWindow.clear();
        releasePageSnapshot();
        fittedReaderBottomInset = -1;
        fittedReaderFontSize = -1f;
        fittedReaderVisibleHeight = -1;
        readerContainerWidth = -1;
        int readerTheme = appTheme();
        applyWindowColors(readerTheme);
        applyKeepScreenOn(readingKeepScreenOn());
        int bg = backgroundColor(readerTheme);
        int fg = textColor(readerTheme);
        boolean darkTheme = isDarkTheme(readerTheme);
        int menuBg = darkTheme ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE;
        int menuFg = darkTheme ? UiKit.DARK_TEXT : UiKit.LIGHT_TEXT;
        int menuMuted = darkTheme ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED;

        FrameLayout frame = new ReaderChrome(this, bg);
        readerFrame = frame;

        readerRoot = new LinearLayout(this);
        readerRoot.setOrientation(LinearLayout.VERTICAL);
        readerRoot.setBackgroundColor(bg);
        readerRoot.setClipChildren(true);
        readerRoot.setClipToPadding(true);

        readerTopBar = ReaderChrome.menu(this, darkTheme, true);

        LinearLayout fontControls = new LinearLayout(this);
        fontControls.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);

        Button smaller = makeButton("A−");
        smaller.setContentDescription("减小字号");
        UiKit.styleButton(this, smaller,
                darkTheme ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT,
                menuFg, 14);
        smaller.setPadding(0, 0, 0, 0);
        smaller.setOnClickListener(v -> updateFontSize(-2f));
        fontControls.addView(smaller, new LinearLayout.LayoutParams(dp(48), dp(48)));

        Button larger = makeButton("A+");
        larger.setContentDescription("增大字号");
        UiKit.styleButton(this, larger,
                darkTheme ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT,
                menuFg, 14);
        larger.setPadding(0, 0, 0, 0);
        larger.setOnClickListener(v -> updateFontSize(2f));
        LinearLayout.LayoutParams largerLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        fontControls.addView(larger, largerLp);
        readerTopBar.addView(fontControls, new LinearLayout.LayoutParams(0, dp(48), 1));

        ImageButton search = makeIconButton();
        search.setImageResource(R.drawable.ic_search);
        search.setContentDescription("搜索当前书籍");
        UiKit.styleIconButton(this, search, menuFg,
                darkTheme ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT, 14);
        search.setOnClickListener(v -> openSearchPage());
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        searchLp.leftMargin = dp(4);
        readerTopBar.addView(search, searchLp);

        ImageButton theme = makeIconButton();
        theme.setImageResource(darkTheme ? R.drawable.ic_sun : R.drawable.ic_moon);
        UiKit.styleIconButton(this, theme, menuFg,
                darkTheme ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT, 14);
        theme.setContentDescription(darkTheme ? "切换到浅色主题" : "切换到深色主题");
        theme.setOnClickListener(v -> {
            saveCurrentProgress();
            setAppTheme(isDarkTheme(appTheme()) ? THEME_LIGHT : THEME_DARK);
            readerMenusOpen = true;
            showReader(book);
        });
        keepScreenOnButton = makeIconButton();
        keepScreenOnButton.setImageResource(R.drawable.ic_screen_lock);
        keepScreenOnButton.setOnClickListener(v -> {
            boolean enabled = !readingKeepScreenOn();
            setReadingKeepScreenOn(enabled);
            applyKeepScreenOn(enabled);
            refreshKeepScreenOnButton();
        });
        refreshKeepScreenOnButton();
        LinearLayout.LayoutParams keepScreenOnLp =
                new LinearLayout.LayoutParams(dp(48), dp(48));
        keepScreenOnLp.leftMargin = dp(4);
        readerTopBar.addView(keepScreenOnButton, keepScreenOnLp);

        autoPageButton = makeIconButton();
        autoPageButton.setImageResource(R.drawable.ic_auto_page);
        autoPageButton.setContentDescription(autoPageDescription(autoPageSeconds));
        autoPageButton.setOnClickListener(v -> {
            autoPageSeconds = autoPageSeconds == AutoPageOptions.OFF
                    ? readingAutoPageInterval()
                    : AutoPageOptions.OFF;
            refreshAutoPageButton();
            scheduleAutoPage();
        });
        refreshAutoPageButton();
        LinearLayout.LayoutParams autoPageLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        autoPageLp.leftMargin = dp(4);
        readerTopBar.addView(autoPageButton, autoPageLp);

        ImageButton settings = makeIconButton();
        settings.setImageResource(R.drawable.ic_settings);
        UiKit.styleIconButton(this, settings, menuFg,
                darkTheme ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT, 14);
        settings.setContentDescription("阅读设置");
        settings.setOnClickListener(v -> openSettingsPage(SETTINGS_READING));
        LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        settingsLp.leftMargin = dp(4);
        readerTopBar.addView(settings, settingsLp);

        readerScroll = new AccessibleScrollView(this);
        readerScroll.setFillViewport(true);
        readerScroll.setClipToPadding(true);
        readerScroll.setClipChildren(true);
        applyReaderSafePadding();

        readerText = new ReaderPageTextView(this);
        readerText.setOnSelectionStarted(this::disableAutoPage);
        readerText.setTextColor(fg);
        readerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, readingFontSize());
        readerText.setTypeface(readerTypeface(readingFontFamily()));
        // The viewport is fitted to whole rendered rows, so font padding must not add
        // an extra partial row above or below the text layout.
        readerText.setIncludeFontPadding(false);
        readerText.setPadding(dp(22), 0, dp(22), 0);
        applyReaderLineSpacing(readingFontSize());
        readerScroll.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (pageAnimating) return true;
            if (action == MotionEvent.ACTION_DOWN && areReaderMenusVisible()) {
                touchStartX = event.getX();
                touchStartY = event.getY();
                touchMoved = false;
                edgeBackCandidate = false;
                edgeBackTriggered = false;
                touchStartedWithMenusOpen = false;
                menuDismissTouch = true;
                hideReaderMenus();
                return true;
            }
            if (menuDismissTouch) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    menuDismissTouch = false;
                }
                return true;
            }
            if (readerText.handleSelectionTouch(event, v)) return true;
            if (action == MotionEvent.ACTION_DOWN) {
                touchStartX = event.getX();
                touchStartY = event.getY();
                edgeBackCandidate = touchStartX <= dp(tapToleranceDp());
                edgeBackTriggered = false;
                touchMoved = false;
                touchStartedWithMenusOpen = areReaderMenusVisible();
                if (edgeBackCandidate) {
                    return true;
                }
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dx = event.getX() - touchStartX;
                float dy = Math.abs(event.getY() - touchStartY);
                if (Math.abs(dx) > dp(tapToleranceDp()) || dy > dp(tapToleranceDp())) {
                    touchMoved = true;
                }
                if (edgeBackCandidate && !edgeBackTriggered
                        && dx >= dp(swipeThresholdDp()) && dy <= dp(96)) {
                    edgeBackTriggered = true;
                    saveCurrentProgress();
                    onBackPressed();
                    return true;
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (edgeBackCandidate) {
                    float dx = event.getX() - touchStartX;
                    float dy = Math.abs(event.getY() - touchStartY);
                    boolean isTap = action == MotionEvent.ACTION_UP
                            && Math.abs(dx) <= dp(tapToleranceDp())
                            && dy <= dp(tapToleranceDp());
                    edgeBackCandidate = false;
                    if (isTap && touchStartedWithMenusOpen) {
                        hideReaderMenus();
                        return true;
                    }
                    if (isTap) {
                        v.performClick();
                        handleReaderTap(event.getX());
                    } else if (action == MotionEvent.ACTION_UP && currentBook != null && currentBook.pageMode) {
                        handlePageSwipe(dx, dy);
                    }
                    return true;
                }
            }
            if (action == MotionEvent.ACTION_UP && touchStartedWithMenusOpen) {
                boolean isTap = !touchMoved
                        && Math.abs(event.getX() - touchStartX) <= dp(tapToleranceDp())
                        && Math.abs(event.getY() - touchStartY) <= dp(tapToleranceDp());
                touchStartedWithMenusOpen = false;
                if (isTap) {
                    hideReaderMenus();
                    return true;
                }
            } else if (action == MotionEvent.ACTION_CANCEL) {
                touchStartedWithMenusOpen = false;
            }
            if (action == MotionEvent.ACTION_UP) {
                float dx = event.getX() - touchStartX;
                float dy = Math.abs(event.getY() - touchStartY);
                if (currentBook != null && currentBook.pageMode && handlePageSwipe(dx, dy)) {
                    return true;
                }
                boolean isTap = !touchMoved
                        && Math.abs(event.getX() - touchStartX) <= dp(tapToleranceDp())
                        && Math.abs(event.getY() - touchStartY) <= dp(tapToleranceDp());
                if (isTap) {
                    v.performClick();
                    if (handleReaderTap(event.getX())) return true;
                }
            }
            return currentBook != null && currentBook.pageMode;
        });
        readerScroll.addView(readerText, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        readerRoot.addView(readerScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        FrameLayout.LayoutParams readerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        readerLp.topMargin = readerTopInset();
        readerLp.bottomMargin = readerBottomInset();
        frame.addView(readerRoot, readerLp);
        readerRoot.addOnLayoutChangeListener((v, left, top, right, bottom,
                                              oldLeft, oldTop, oldRight, oldBottom) -> {
            int height = bottom - top;
            int width = right - left;
            boolean widthChanged = width > 0 && width != readerContainerWidth;
            if (height > 0 && (height != readerContainerHeight || widthChanged)) {
                readerContainerHeight = height;
                readerContainerWidth = width;
                if (widthChanged) pageLayoutGeneration++;
                if (readerText != null && currentBook != null) {
                    readerText.post(() -> fitReaderViewportToWholeLines(readingFontSize()));
                    if (widthChanged && !readerPageWindow.isEmpty() && !loadingChunk) {
                        readerText.post(() -> readerText.postOnAnimation(
                                this::rebuildReaderPageWindow));
                    }
                }
            }
        });

        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        topLp.topMargin = readerTopInset() + dp(8);
        topLp.leftMargin = dp(12);
        topLp.rightMargin = dp(12);
        frame.addView(readerTopBar, topLp);

        readerBottomBar = ReaderChrome.menu(this, darkTheme, false);

        seekPanel = new LinearLayout(this);
        seekPanel.setOrientation(LinearLayout.VERTICAL);
        seekPanel.setVisibility(View.GONE);
        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView seekPercentage = ReaderChrome.seekPercentage(this);
        seekPercentage.setTextColor(menuFg);
        seekRow.addView(seekPercentage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        seekBar = new SeekBar(this);
        seekBar.setContentDescription("阅读进度");
        UiKit.styleReaderSeekBar(this, seekBar, darkTheme);
        seekBar.setMax(1000);
        seekBar.setProgress((int) (book.progress * 1000f));
        seekPercentage.setText(String.format(Locale.getDefault(), "%.1f%%", seekBar.getProgress() / 10f));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                seekPercentage.setText(String.format(Locale.getDefault(), "%.1f%%", progress / 10f));
                if (!fromUser) return;
                pendingSeekProgress = progress / 1000f;
                updateProgressText(pendingSeekProgress);
                mainHandler.removeCallbacks(seekPreviewRunnable);
                mainHandler.postDelayed(seekPreviewRunnable, SEEK_PREVIEW_DELAY_MS);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {
                seekTracking = true;
            }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                seekTracking = false;
                mainHandler.removeCallbacks(seekPreviewRunnable);
                loadCacheWindowAtProgress(seekBar.getProgress() / 1000f);
            }
        });
        seekRow.addView(seekBar, new LinearLayout.LayoutParams(0, dp(48), 1));
        TextView end = new TextView(this);
        end.setText(R.string.percent_end);
        end.setTextColor(menuMuted);
        end.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        end.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        seekRow.addView(end, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        seekPanel.addView(seekRow);

        readerBottomBar.addView(seekPanel);

        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);

        ImageButton catalog = makeIconButton();
        catalog.setImageResource(R.drawable.ic_toc);
        catalog.setContentDescription("目录");
        UiKit.styleIconButton(this, catalog, menuFg,
                darkTheme ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT, 14);
        catalog.setOnClickListener(v -> openCatalogPage());
        nav.addView(catalog, new LinearLayout.LayoutParams(dp(48), dp(48)));

        ImageButton bookmark = makeIconButton();
        bookmark.setImageResource(R.drawable.ic_bookmark);
        bookmark.setContentDescription("添加书签");
        UiKit.styleIconButton(this, bookmark, menuFg,
                darkTheme ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT, 14);
        bookmark.setOnClickListener(v -> saveCurrentBookmark());
        LinearLayout.LayoutParams bookmarkLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        bookmarkLp.leftMargin = dp(4);
        nav.addView(bookmark, bookmarkLp);

        LinearLayout progressControls = new LinearLayout(this);
        progressControls.setGravity(Gravity.CENTER_VERTICAL);
        progressControls.setBackground(UiKit.rounded(this,
                darkTheme ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT, 15));

        progressButton = makeButton("");
        progressButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        progressButton.setGravity(Gravity.CENTER);
        progressButton.setIncludeFontPadding(false);
        progressButton.setSingleLine(true);
        progressButton.setPadding(0, 0, 0, 0);
        UiKit.styleButton(this, progressButton, Color.TRANSPARENT, menuFg, 11);
        progressButton.setOnClickListener(v -> toggleSeekPanel());
        progressButton.setContentDescription("调整阅读进度");
        progressControls.addView(progressButton, new LinearLayout.LayoutParams(0, dp(48), 1));

        LinearLayout progressStepsRow = new LinearLayout(this);
        progressStepsRow.setGravity(Gravity.CENTER);
        seekPanel.addView(progressStepsRow);
        int[] progressIcons = {R.drawable.ic_progress_back, R.drawable.ic_progress_back_fine,
                R.drawable.ic_progress_forward_fine, R.drawable.ic_progress_forward};
        String[] progressDescriptions = {"后退 1%", "后退 0.01%", "前进 0.01%", "前进 1%"};
        float[] progressSteps = {-1f, -0.01f, 0.01f, 1f};
        for (int i = 0; i < progressIcons.length; i++) {
            ImageButton step = makeIconButton();
            step.setImageResource(progressIcons[i]);
            step.setContentDescription(progressDescriptions[i]);
            UiKit.styleIconButton(this, step, menuFg, Color.TRANSPARENT, 11);
            step.setPadding(dp(6), dp(6), dp(6), dp(6));
            configureRepeatingProgressStep(step, progressSteps[i]);
            progressStepsRow.addView(step, new LinearLayout.LayoutParams(dp(48), dp(48)));
        }
        LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        progressLp.leftMargin = dp(6);
        nav.addView(progressControls, progressLp);
        LinearLayout.LayoutParams themeLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        themeLp.leftMargin = dp(4);
        nav.addView(theme, themeLp);
        readerBottomBar.addView(nav);

        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        bottomLp.bottomMargin = readerBottomInset();
        bottomLp.leftMargin = dp(12);
        bottomLp.rightMargin = dp(12);
        frame.addView(readerBottomBar, bottomLp);

        if (temporarySearchReading && searchSession != null) {
            ImageButton returnToSearch = makeIconButton();
            returnToSearch.setImageResource(R.drawable.ic_arrow_back);
            UiKit.styleIconButton(this, returnToSearch, menuFg, menuBg, 16);
            returnToSearch.setContentDescription("返回搜索结果");
            returnToSearch.setOnClickListener(v -> returnToSearchPage());
            FrameLayout.LayoutParams returnLp = new FrameLayout.LayoutParams(
                    dp(48), dp(48), Gravity.TOP | Gravity.START);
            returnLp.leftMargin = dp(12);
            returnLp.topMargin = readerTopInset();
            frame.addView(returnToSearch, returnLp);
        }

        pageIndicator = new TextView(this);
        pageIndicator.setTextColor(Color.WHITE);
        pageIndicator.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        pageIndicator.setGravity(Gravity.CENTER);
        pageIndicator.setIncludeFontPadding(false);
        pageIndicator.setPadding(dp(14), dp(8), dp(14), dp(8));
        pageIndicator.setBackground(UiKit.rounded(this, UiKit.withAlpha(Color.BLACK, 180), 18));
        pageIndicator.setAlpha(0f);
        FrameLayout.LayoutParams pageIndicatorLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        pageIndicatorLp.bottomMargin = readerBottomInset() + dp(24);
        frame.addView(pageIndicator, pageIndicatorLp);

        setContentView(frame);
        long requestedOffset = book.offset;
        frame.post(this::alignMenusToReaderViewport);
        loadCacheWindowAtOffset(requestedOffset, true);
        if (readerMenusOpen) {
            showReaderMenusImmediately();
        }
        scheduleAutoPage();
    }

    private void openSearchPage() {
        if (currentBook == null) return;
        if (syncCoordinator != null) syncCoordinator.setReaderActive(false, false);
        saveCurrentProgress();
        flushReaderCacheWrite();
        cancelReaderPipelineWork();
        releasePageSnapshot();
        searchOpen = true;
        temporarySearchReading = false;
        searchSession = null;
        showSearchPage();
    }

    private boolean isAutoTocEnabled() {
        return readingPreferences != null && readingPreferences.autoToc();
    }

    private void scheduleMissingTocGeneration() {
        for (Book book : new ArrayList<>(books)) {
            catalog.generate(book, this::isAutoTocEnabled, true, (document, error) -> { });
        }
    }

    private void generateTocInBackground(Book book, boolean notify) {
        catalog.generate(book, () -> true, false, (document, error) -> {
            if (!notify) return;
            if (error != null) {
                Toast.makeText(this, "目录生成失败：" + error.getMessage(), Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, document.entries.isEmpty() ? "未识别到目录" : "目录已生成", Toast.LENGTH_SHORT).show();
                if (catalogOpen && currentBook == book && !document.entries.isEmpty()) showCatalogPage(book, document);
            }
        });
    }

    private void openCatalogPage() {
        if (currentBook == null) return;
        if (syncCoordinator != null) syncCoordinator.setReaderActive(false, false);
        TocDocument document = catalog.read(currentBook);
        saveCurrentProgress();
        disableAutoPage();
        cancelReaderPipelineWork();
        releasePageSnapshot();
        catalogOpen = true;
        showCatalogPage(currentBook, document);
    }

    private void saveCurrentBookmark() {
        if (currentBook == null) return;
        saveCurrentProgress();
        boolean added = catalog.bookmark(currentBook);
        Toast.makeText(this, added ? "书签已保存" : "当前位置已有书签",
                Toast.LENGTH_SHORT).show();
    }

    private void showCatalogPage(Book book, TocDocument document) {
        int theme = appTheme();
        applyWindowColors(theme);
        boolean dark = isDarkTheme(theme);
        int background = backgroundColor(theme);
        int surface = dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE;
        int variant = dark ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT;
        int text = textColor(theme);
        int muted = dark ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED;
        int accent = dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(background);
        root.setPadding(dp(12), statusBarHeight() + dp(10), dp(12), navigationBarHeight() + dp(8));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton back = makeIconButton();
        back.setImageResource(R.drawable.ic_arrow_back);
        back.setContentDescription("返回阅读");
        UiKit.styleIconButton(this, back, text, variant, 14);
        back.setOnClickListener(v -> onBackPressed());
        header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = new TextView(this);
        title.setText(shortBookTitle(book.title));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        UiKit.styleTitle(title, text, 22);
        title.setPadding(dp(12), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
        root.addView(header);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabs.setBackground(UiKit.rounded(this, surface, 18));
        Button directoryTab = makeButton("目录");
        Button bookmarkTab = makeButton("书签");
        UiKit.styleButton(this, directoryTab, variant, accent, 14);
        UiKit.styleButton(this, bookmarkTab, Color.TRANSPARENT, text, 14);
        tabs.addView(directoryTab, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams bookmarkTabLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        bookmarkTabLp.leftMargin = dp(4);
        tabs.addView(bookmarkTab, bookmarkTabLp);
        LinearLayout.LayoutParams tabsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        tabsLp.topMargin = dp(8);
        root.addView(tabs, tabsLp);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(10), 0, dp(16));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        directoryTab.setOnClickListener(v -> {
            UiKit.styleButton(this, directoryTab, variant, accent, 14);
            UiKit.styleButton(this, bookmarkTab, Color.TRANSPARENT, text, 14);
            renderDirectoryTab(content, book, document, surface, variant, text, muted, accent);
        });
        bookmarkTab.setOnClickListener(v -> {
            UiKit.styleButton(this, directoryTab, Color.TRANSPARENT, text, 14);
            UiKit.styleButton(this, bookmarkTab, variant, accent, 14);
            renderBookmarkTab(content, book, surface, text, muted, accent);
        });

        setContentView(root);
        renderDirectoryTab(content, book, document, surface, variant, text, muted, accent);
    }

    private void renderDirectoryTab(LinearLayout list, Book book, TocDocument document,
                                    int surface, int variant, int text, int muted, int accent) {
        list.removeAllViews();
        if (document == null || document.entries.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("目录不存在，请手工生成目录");
            empty.setTextColor(muted);
            empty.setGravity(Gravity.CENTER);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            empty.setPadding(dp(16), dp(38), dp(16), dp(20));
            list.addView(empty);
            Button generate = makeButton("生成目录");
            UiKit.styleButton(this, generate, variant, accent, 16);
            generate.setOnClickListener(v -> {
                generateTocInBackground(book, true);
                Toast.makeText(this, "正在后台生成目录", Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams generateLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
            generateLp.leftMargin = dp(30);
            generateLp.rightMargin = dp(30);
            list.addView(generate, generateLp);
            return;
        }
        for (TocEntry entry : document.entries) {
            TextView item = new TextView(this);
            item.setText(entry.title);
            item.setTextColor(entry.level == 1 ? text : muted);
            item.setTextSize(TypedValue.COMPLEX_UNIT_SP, entry.level == 1 ? 17 : 15);
            item.setTypeface(entry.level == 1
                    ? android.graphics.Typeface.DEFAULT_BOLD
                    : android.graphics.Typeface.DEFAULT);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(16 + (entry.level - 1) * 18), dp(12), dp(14), dp(12));
            item.setBackground(UiKit.interactive(this,
                    entry.level == 1 ? variant : surface, entry.level == 1 ? 14 : 8,
                    UiKit.withAlpha(accent, 28)));
            item.setOnClickListener(v -> jumpToCatalogOffset(book, entry.offset));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = entry.level == 1 ? dp(10) : dp(2);
            list.addView(item, lp);
        }
    }

    private void renderBookmarkTab(LinearLayout list, Book book, int surface,
                                   int text, int muted, int accent) {
        list.removeAllViews();
        List<Bookmark> bookmarks = catalog.bookmarks(book);
        if (bookmarks.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有书签\n在阅读页点击书签按钮即可保存当前位置");
            empty.setTextColor(muted);
            empty.setGravity(Gravity.CENTER);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            empty.setLineSpacing(dp(6), 1f);
            empty.setPadding(dp(16), dp(48), dp(16), dp(20));
            list.addView(empty);
            return;
        }
        for (int index = 0; index < bookmarks.size(); index++) {
            Bookmark bookmark = bookmarks.get(index);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(16), dp(14), dp(16), dp(14));
            row.setBackground(UiKit.interactive(this, surface, 14,
                    UiKit.withAlpha(accent, 28)));
            TextView name = new TextView(this);
            name.setText("书签 " + (index + 1));
            UiKit.styleTitle(name, text, 16);
            row.addView(name);
            float percent = book.fileSize <= 0 ? 0f
                    : bookmark.offset * 100f / book.fileSize;
            TextView detail = new TextView(this);
            detail.setText(String.format(Locale.getDefault(), "%.2f%% · %s",
                    percent, bookmarkDisplayTime(bookmark.createdAt)));
            detail.setTextColor(muted);
            detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            detail.setPadding(0, dp(6), 0, 0);
            row.addView(detail);
            row.setOnClickListener(v -> jumpToCatalogOffset(book, bookmark.offset));
            Button remove = makeButton("删除书签");
            UiKit.styleButton(this, remove, Color.TRANSPARENT, muted, 12);
            remove.setOnClickListener(v -> showModernConfirmDialog("删除此书签？",
                    "只删除这个书签，不改变书籍和阅读进度。", "取消", "删除", true, null, () -> {
                        catalog.deleteBookmark(bookmark);
                        renderBookmarkTab(list, book, surface, text, muted, accent);
                    }));
            row.addView(remove, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            list.addView(row, lp);
        }
    }

    private String bookmarkDisplayTime(long timestamp) {
        long elapsed = Math.max(0L, System.currentTimeMillis() - timestamp);
        if (elapsed < 60L * 60L * 1000L) return "刚刚";
        return relativeReadTime(timestamp);
    }

    private void jumpToCatalogOffset(Book book, long offset) {
        if (syncCoordinator != null && syncCoordinator.isPreparing(book.id)) return;
        temporarySearchReading = false;
        searchOpen = false;
        searchSession = null;
        applyFormalProgress(book, offset, null);
        saveBooks();
        catalogOpen = false;
        showReader(book);
    }

    private void openSettingsPage(int initialTab) {
        settingsOpenedFromLibrary = currentBook == null;
        if (currentBook != null) saveCurrentProgress();
        if (syncCoordinator != null) syncCoordinator.setReaderActive(false, false);
        disableAutoPage();
        cancelReaderPipelineWork();
        releasePageSnapshot();
        settingsOpen = true;
        applyKeepScreenOn(false);
        showSettingsPage(currentBook, initialTab);
    }

    private void showSettingsPage(Book book, int initialTab) {
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        currentSettingsTab = initialTab;
        int theme = appTheme();
        applyWindowColors(theme);
        boolean dark = isDarkTheme(theme);
        int background = backgroundColor(theme);
        int surface = dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE;
        int text = textColor(theme);
        int muted = dark ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED;
        int accent = dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT;
        int accentContainer = dark ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER;
        int surfaceVariant = dark ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(background);
        root.setPadding(dp(8), dp(12), dp(8), dp(12));

        FrameLayout navigation = new FrameLayout(this);
        navigation.setPadding(dp(6), dp(6), dp(6), dp(6));
        UiKit.styleCard(this, navigation, surfaceVariant, 22, 2);

        ImageButton back = makeIconButton();
        back.setImageResource(R.drawable.ic_arrow_back);
        UiKit.styleIconButton(this, back, text, surface, 14);
        back.setContentDescription(settingsOpenedFromLibrary ? "返回书架" : "返回阅读");
        back.setOnClickListener(v -> onBackPressed());
        FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams(dp(48), dp(48),
                Gravity.CENTER_VERTICAL | Gravity.START);
        navigation.addView(back, backLp);

        boolean showGeneral = initialTab == SETTINGS_GENERAL;
        boolean showReading = initialTab == SETTINGS_READING;
        boolean showSync = initialTab == SETTINGS_SYNC;
        LinearLayout tabs = new LinearLayout(this);
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabs.setBackground(UiKit.rounded(this, surface, 18));
        Button general = makeSettingsNavButton("常规", showGeneral, text, accent,
                accentContainer);
        tabs.addView(general, new LinearLayout.LayoutParams(dp(72), dp(48)));

        Button reading = makeSettingsNavButton("阅读", showReading, text, accent,
                accentContainer);
        LinearLayout.LayoutParams readingLp = new LinearLayout.LayoutParams(dp(72), dp(48));
        tabs.addView(reading, readingLp);
        Button sync = makeSettingsNavButton("同步", showSync, text, accent,
                accentContainer);
        tabs.addView(sync, new LinearLayout.LayoutParams(dp(72), dp(48)));
        FrameLayout.LayoutParams tabsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48),
                Gravity.CENTER_VERTICAL | Gravity.END);
        navigation.addView(tabs, tabsLp);
        general.setOnClickListener(v -> {
            currentSettingsTab = SETTINGS_GENERAL;
            styleSettingsNavButton(general, true, text, accent, accentContainer);
            styleSettingsNavButton(reading, false, text, accent, accentContainer);
            styleSettingsNavButton(sync, false, text, accent, accentContainer);
            renderGeneralSettings(surface, text, muted, accent);
        });
        reading.setOnClickListener(v -> {
            currentSettingsTab = SETTINGS_READING;
            styleSettingsNavButton(general, false, text, accent, accentContainer);
            styleSettingsNavButton(reading, true, text, accent, accentContainer);
            styleSettingsNavButton(sync, false, text, accent, accentContainer);
            renderReadingSettings(surface, text, muted, accent, accentContainer);
        });
        sync.setOnClickListener(v -> {
            currentSettingsTab = SETTINGS_SYNC;
            styleSettingsNavButton(general, false, text, accent, accentContainer);
            styleSettingsNavButton(reading, false, text, accent, accentContainer);
            styleSettingsNavButton(sync, true, text, accent, accentContainer);
            renderSyncSettings(surface, text, muted, accent, accentContainer);
            if (syncCoordinator != null) syncCoordinator.preloadDevices();
        });

        root.addView(navigation, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        settingsContent = new LinearLayout(this);
        settingsContent.setOrientation(LinearLayout.VERTICAL);
        settingsContent.setPadding(0, dp(4), 0, dp(16));
        settingsScroll = new ScrollView(this);
        settingsScroll.setFillViewport(true);
        settingsScroll.addView(settingsContent);
        LinearLayout.LayoutParams contentLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        contentLp.topMargin = dp(8);
        root.addView(settingsScroll, contentLp);

        setContentView(root);
        installSettingsKeyboardAvoidance(root);
        if (showGeneral) renderGeneralSettings(surface, text, muted, accent);
        else if (showReading) renderReadingSettings(surface, text, muted, accent, accentContainer);
        else {
            renderSyncSettings(surface, text, muted, accent, accentContainer);
            if (syncCoordinator != null) syncCoordinator.preloadDevices();
        }
    }

    private Button makeSettingsNavButton(String label, boolean selected, int text, int accent,
                                         int accentContainer) {
        Button button = makeButton(label);
        styleSettingsNavButton(button, selected, text, accent, accentContainer);
        button.setGravity(Gravity.CENTER);
        button.setPadding(0, 0, 0, 0);
        return button;
    }

    private void styleSettingsNavButton(Button button, boolean selected, int text, int accent,
                                        int accentContainer) {
        UiKit.styleButton(this, button, selected ? accentContainer : Color.TRANSPARENT,
                selected ? accent : text, 14);
    }


    private void renderGeneralSettings(int surface, int text, int muted, int accent) {
        if (settingsContent == null) return;
        settingsContent.removeAllViews();
        int accentContainer = isDarkTheme(appTheme())
                ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER;
        LinearLayout theme = createSettingsSection("应用主题",
                "应用内的书架、阅读、搜索和设置页面都会使用此主题。",
                surface, text, muted);
        addChoiceButtons(settingsControl(theme), new String[]{"浅色", "深色"},
                new int[]{THEME_LIGHT, THEME_DARK}, appTheme(), value -> {
                    setAppTheme(value);
                    showSettingsPage(currentBook, SETTINGS_GENERAL);
                }, text, accent,
                accentContainer,
                surface);
        settingsContent.addView(theme, settingsSectionLayoutParams());
        LinearLayout toc = createSettingsSection("TXT 自动生成目录",
                "开启后在后台识别卷、章、节并保存对应的精确字节位置。",
                surface, text, muted);
        Button tocToggle = makeSettingsToggleButton(isAutoTocEnabled(), text, accent,
                accentContainer, surface);
        tocToggle.setContentDescription("TXT 自动生成目录");
        tocToggle.setOnClickListener(v -> {
            boolean enabled = !isAutoTocEnabled();
            readingPreferences.setAutoToc(enabled);
            styleSettingsToggleButton(tocToggle, enabled, text, accent, accentContainer, surface);
            if (enabled) scheduleMissingTocGeneration();
        });
        settingsControl(toc).addView(tocToggle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        settingsContent.addView(toc, settingsSectionLayoutParams());
        settingsScroll.scrollTo(0, 0);
    }

    private void renderSyncSettingsForCurrentTheme() {
        int theme = appTheme();
        boolean dark = isDarkTheme(theme);
        renderSyncSettings(dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE,
                textColor(theme), dark ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED,
                dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT,
                dark ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER);
    }

    private void renderSyncSettings(int surface, int text, int muted, int accent,
                                    int accentContainer) {
        if (settingsContent == null || settingsScroll == null || syncCoordinator == null) return;
        settingsContent.removeAllViews();
        boolean dark = isDarkTheme(appTheme());
        int variant = isDarkTheme(appTheme())
                ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT;
        SyncUiState state = syncUiState == null ? syncCoordinator.state() : syncUiState;
        if (syncEmailDraft == null) syncEmailDraft = syncCoordinator.configuredEmail();
        if (syncDeviceDraft == null) syncDeviceDraft = syncCoordinator.deviceName();
        if (syncServerDraft == null) syncServerDraft = syncCoordinator.serverUrl();
        if (syncEmailSaveStatus == null) syncEmailSaveStatus = "已保存";
        if (syncDeviceSaveStatus == null) syncDeviceSaveStatus = "已保存";
        if (syncServerSaveStatus == null) syncServerSaveStatus = "已保存";

        LinearLayout configurationCard = makeSyncCard("同步设置", "", surface, text, muted);
        EditText emailInput = new EditText(this);
        emailInput.setSingleLine(true);
        emailInput.setHint("请输入同步邮箱");
        emailInput.setText(syncEmailDraft);
        styleSyncInput(emailInput, text, muted, variant,
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        emailInput.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        makeSettingsInputKeyboardAware(emailInput);
        trackSyncDraft(emailInput, value -> {
            syncEmailDraft = value;
            scheduleSyncEmailSave(emailInput, value, SYNC_CONFIGURATION_SAVE_DELAY_MS);
        });
        emailInput.setOnEditorActionListener((view, actionId, event) -> {
            scheduleSyncEmailSave(emailInput, emailInput.getText().toString(), 0L);
            return false;
        });
        addSyncConfigurationField(configurationCard, "邮箱", null, emailInput,
                syncEmailSaveStatus, text, muted, accent);

        EditText deviceInput = new EditText(this);
        deviceInput.setSingleLine(true);
        deviceInput.setHint("请输入当前设备名称");
        deviceInput.setText(syncDeviceDraft);
        styleSyncInput(deviceInput, text, muted, variant,
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_NORMAL);
        deviceInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(20)});
        deviceInput.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        makeSettingsInputKeyboardAware(deviceInput);
        trackSyncDraft(deviceInput, value -> {
            syncDeviceDraft = value;
            scheduleSyncDeviceSave(deviceInput, value, SYNC_CONFIGURATION_SAVE_DELAY_MS);
        });
        deviceInput.setOnEditorActionListener((view, actionId, event) -> {
            scheduleSyncDeviceSave(deviceInput, deviceInput.getText().toString(), 0L);
            return false;
        });
        addSyncConfigurationField(configurationCard, "当前设备",
                "设备名称最多 20 个字符，用于区分不同设备。", deviceInput,
                syncDeviceSaveStatus, text, muted, accent);

        EditText serverInput = new EditText(this);
        serverInput.setSingleLine(true);
        serverInput.setHint("请输入 HTTPS 服务器地址");
        serverInput.setText(syncServerDraft);
        styleSyncInput(serverInput, text, muted, variant,
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        serverInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        makeSettingsInputKeyboardAware(serverInput);
        trackSyncDraft(serverInput, value -> {
            syncServerDraft = value;
            scheduleSyncServerSave(serverInput, value, SYNC_CONFIGURATION_SAVE_DELAY_MS);
        });
        serverInput.setOnEditorActionListener((view, actionId, event) -> {
            scheduleSyncServerSave(serverInput, serverInput.getText().toString(), 0L);
            return false;
        });
        addSyncConfigurationField(configurationCard, "服务器地址", "仅支持 HTTPS 地址。",
                serverInput, syncServerSaveStatus, text, muted, accent);

        LinearLayout statusCard = makeSyncCard("状态", "", surface, text, muted);
        addSyncStatusRow(statusCard, "同步状态", syncStatusText(state), text, muted);
        addSyncDivider(statusCard, variant);
        addSyncStatusRow(statusCard, "最后同步",
                state == null || state.lastSuccessAtMs <= 0L
                        ? "尚未同步" : formatSyncTime(state.lastSuccessAtMs),
                text, muted);
        addSyncDivider(statusCard, variant);
        if (!TextUtils.isEmpty(syncSettingsError)) {
            TextView error = new TextView(this);
            error.setText(syncSettingsError);
            error.setTextColor(dark ? Color.rgb(255, 180, 178) : Color.rgb(150, 24, 27));
            error.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            error.setPadding(0, dp(10), 0, 0);
            statusCard.addView(error);
        }
        Button refresh = makeButton(state != null && state.busy ? "同步中…" : "同步刷新");
        UiKit.styleButton(this, refresh, accentContainer, accent, 14);
        refresh.setEnabled(state == null || !state.busy);
        refresh.setOnClickListener(v -> {
            String email = SyncTokenStore.normalizeEmail(emailInput.getText().toString());
            String device = SyncTokenStore.normalizeDeviceName(
                    deviceInput.getText().toString());
            String server = SyncServerConfig.normalize(serverInput.getText().toString());
            if (!ProgressSyncCoordinator.isConfigurationComplete(email, device, server)) {
                syncSettingsError = "请先完成同步配置";
                renderSyncSettingsForCurrentTheme();
                return;
            }
            syncSettingsError = null;
            refresh.setEnabled(false);
            refresh.setText("同步中…");
            ProgressSyncCoordinator.ActionCallback<Void> callback = result -> {
                if (result.isSuccess()) {
                    syncSettingsError = null;
                    Toast.makeText(this, "同步状态已刷新", Toast.LENGTH_SHORT).show();
                } else {
                    syncSettingsError = syncActionErrorMessage(result.errorCode);
                }
                renderSyncSettingsForCurrentTheme();
            };
            syncCoordinator.saveConfiguration(email, device, server, saved -> {
                if (!saved.isSuccess()) {
                    syncSettingsError = "请先完成同步配置";
                    renderSyncSettingsForCurrentTheme();
                    return;
                }
                syncEmailDraft = email;
                syncDeviceDraft = device;
                syncServerDraft = server;
                syncEmailSaveStatus = "已保存";
                syncDeviceSaveStatus = "已保存";
                syncServerSaveStatus = "已保存";
                SyncUiState current = syncCoordinator.state();
                if (current != null && current.enabled && !current.configurationChanged
                        && current.availability != SyncAvailability.TOKEN_REQUIRED) {
                    syncCoordinator.refreshRemote(callback);
                } else {
                    syncCoordinator.startSync(email, device, callback);
                }
            });
        });
        LinearLayout.LayoutParams refreshLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        refreshLp.topMargin = dp(10);
        statusCard.addView(refresh, refreshLp);

        LinearLayout devicesCard = makeSyncCard("同步设备管理", "", surface, text, muted);
        Button devices = makeButton("设备管理");
        UiKit.styleButton(this, devices, variant, text, 14);
        devices.setOnClickListener(v -> showSyncDevices(deviceInput.getText().toString()));
        devicesCard.addView(devices, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        if (currentBook != null) {
            Book targetBook = currentBook;
            Button removeProgress = makeButton("删除当前书籍的云端进度");
            UiKit.styleButton(this, removeProgress, Color.TRANSPARENT, muted, 14);
            removeProgress.setOnClickListener(v -> confirmDeleteBookCloudProgress(targetBook));
            devicesCard.addView(removeProgress, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        }

        settingsContent.addView(statusCard, syncCardLayoutParams());
        settingsContent.addView(configurationCard, syncCardLayoutParams());
        settingsContent.addView(devicesCard, syncCardLayoutParams());
        settingsScroll.scrollTo(0, 0);
    }

    private void addSyncConfigurationField(LinearLayout card, String label, String note,
                                           EditText input, String saveStatus, int text,
                                           int muted, int accent) {
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText(label);
        title.setTextColor(text);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        labels.addView(title);
        if (!TextUtils.isEmpty(note)) {
            TextView description = new TextView(this);
            description.setText(note);
            description.setTextColor(muted);
            description.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            description.setPadding(0, dp(2), 0, 0);
            labels.addView(description);
        }
        heading.addView(labels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView status = new TextView(this);
        status.setText(saveStatus);
        status.setTextColor("已保存".equals(saveStatus) ? accent : muted);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        status.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(dp(72), dp(48));
        statusLp.leftMargin = dp(8);
        heading.addView(status, statusLp);
        input.setTag(status);
        LinearLayout.LayoutParams headingLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headingLp.topMargin = card.getChildCount() > 1 ? dp(12) : dp(6);
        card.addView(heading, headingLp);
        card.addView(input, syncFieldLayoutParams());
    }

    private void addSyncStatusRow(LinearLayout parent, String label, String value,
                                  int text, int muted) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(this);
        name.setText(label);
        name.setTextColor(text);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        row.addView(name, new LinearLayout.LayoutParams(0, dp(52), 1));
        TextView detail = new TextView(this);
        detail.setText(value);
        detail.setTextColor(muted);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        detail.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        detail.setSingleLine(true);
        row.addView(detail, new LinearLayout.LayoutParams(0, dp(52), 1));
        parent.addView(row);
    }

    private void addSyncDivider(LinearLayout parent, int color) {
        View divider = new View(this);
        divider.setBackgroundColor(UiKit.withAlpha(color, 150));
        parent.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
    }

    private String syncStatusText(SyncUiState state) {
        if (state == null || !state.enabled) return "未同步";
        if (state.busy) return "同步中";
        if (state.configurationChanged) return "正在应用配置";
        if (state.availability == SyncAvailability.OFFLINE) return "离线";
        if (state.availability == SyncAvailability.SERVICE_UNAVAILABLE) return "同步失败";
        if (state.availability == SyncAvailability.TOKEN_REQUIRED) return "需要重新启动";
        return state.lastSuccessAtMs > 0L ? "已同步" : "已启动";
    }

    private void scheduleSyncEmailSave(EditText input, String value, long delayMs) {
        if (pendingSyncEmailSave != null) mainHandler.removeCallbacks(pendingSyncEmailSave);
        syncEmailSaveStatus = "正在保存…";
        updateSyncSaveStatus(input, syncEmailSaveStatus);
        pendingSyncEmailSave = () -> {
            if (!value.equals(syncEmailDraft)) return;
            syncCoordinator.saveConfiguredEmail(value, result -> {
                if (!value.equals(syncEmailDraft)) return;
                if (result.isSuccess()) {
                    syncEmailDraft = SyncTokenStore.normalizeEmail(value);
                    syncEmailSaveStatus = "已保存";
                    syncSettingsError = null;
                } else {
                    syncEmailSaveStatus = "未保存";
                }
                updateSyncSaveStatus(input, syncEmailSaveStatus);
                refreshSyncSettingsAfterAutoSave(input);
            });
        };
        mainHandler.postDelayed(pendingSyncEmailSave, delayMs);
    }

    private void scheduleSyncDeviceSave(EditText input, String value, long delayMs) {
        if (pendingSyncDeviceSave != null) mainHandler.removeCallbacks(pendingSyncDeviceSave);
        syncDeviceSaveStatus = "正在保存…";
        updateSyncSaveStatus(input, syncDeviceSaveStatus);
        pendingSyncDeviceSave = () -> {
            if (!value.equals(syncDeviceDraft)) return;
            syncCoordinator.saveDeviceName(value, result -> {
                if (!value.equals(syncDeviceDraft)) return;
                if (result.isSuccess()) {
                    syncDeviceDraft = SyncTokenStore.normalizeDeviceName(value);
                    syncDeviceSaveStatus = "已保存";
                    syncSettingsError = null;
                } else {
                    syncDeviceSaveStatus = "未保存";
                }
                updateSyncSaveStatus(input, syncDeviceSaveStatus);
                refreshSyncSettingsAfterAutoSave(input);
            });
        };
        mainHandler.postDelayed(pendingSyncDeviceSave, delayMs);
    }

    private void scheduleSyncServerSave(EditText input, String value, long delayMs) {
        if (pendingSyncServerSave != null) mainHandler.removeCallbacks(pendingSyncServerSave);
        syncServerSaveStatus = "正在保存…";
        updateSyncSaveStatus(input, syncServerSaveStatus);
        pendingSyncServerSave = () -> {
            if (!value.equals(syncServerDraft)) return;
            syncCoordinator.saveServerUrl(value, result -> {
                if (!value.equals(syncServerDraft)) return;
                if (result.isSuccess()) {
                    syncServerDraft = SyncServerConfig.normalize(value);
                    syncServerSaveStatus = "已保存";
                    syncSettingsError = null;
                } else {
                    syncServerSaveStatus = "未保存";
                }
                updateSyncSaveStatus(input, syncServerSaveStatus);
                refreshSyncSettingsAfterAutoSave(input);
            });
        };
        mainHandler.postDelayed(pendingSyncServerSave, delayMs);
    }

    private void updateSyncSaveStatus(EditText input, String value) {
        Object tag = input.getTag();
        if (!(tag instanceof TextView)) return;
        TextView status = (TextView) tag;
        status.setText(value);
        int theme = appTheme();
        status.setTextColor("已保存".equals(value)
                ? (isDarkTheme(theme) ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT)
                : (isDarkTheme(theme) ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED));
    }

    private void refreshSyncSettingsAfterAutoSave(EditText input) {
        if (input.hasFocus() || activityDestroyed || !settingsOpen
                || currentSettingsTab != SETTINGS_SYNC) return;
        renderSyncSettingsForCurrentTheme();
    }

    private void trackSyncDraft(EditText input, SyncDraftListener listener) {
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count,
                                                    int after) {
            }

            @Override public void onTextChanged(CharSequence text, int start, int before,
                                                int count) {
            }

            @Override public void afterTextChanged(Editable text) {
                listener.onChanged(text.toString());
            }
        });
    }

    private interface SyncDraftListener {
        void onChanged(String value);
    }

    private void styleSyncInput(EditText input, int text, int muted, int variant, int inputType) {
        input.setInputType(inputType);
        UiKit.styleInput(this, input, text == UiKit.DARK_TEXT);
    }

    private void makeSettingsInputKeyboardAware(EditText input) {
        input.setOnFocusChangeListener((view, focused) -> {
            if (focused) {
                focusedSettingsInput = input;
                revealSettingsInput(input, 0L);
                revealSettingsInput(input, 260L);
            } else if (focusedSettingsInput == input) {
                focusedSettingsInput = null;
            }
        });
        input.setOnClickListener(view -> {
            focusedSettingsInput = input;
            revealSettingsInput(input, 0L);
            revealSettingsInput(input, 260L);
        });
    }

    private void installSettingsKeyboardAvoidance(View root) {
        int horizontalPadding = dp(8);
        int verticalPadding = dp(12);
        root.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            int leftInset;
            int topInset;
            int rightInset;
            int bottomInset;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets bars = windowInsets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = windowInsets.getInsets(WindowInsets.Type.ime());
                leftInset = bars.left;
                topInset = bars.top;
                rightInset = bars.right;
                bottomInset = Math.max(bars.bottom, ime.bottom);
            } else {
                leftInset = windowInsets.getSystemWindowInsetLeft();
                topInset = windowInsets.getSystemWindowInsetTop();
                rightInset = windowInsets.getSystemWindowInsetRight();
                // adjustResize reduces the content window on older Android versions.
                bottomInset = windowInsets.getSystemWindowInsetBottom();
            }
            view.setPadding(horizontalPadding + leftInset, verticalPadding + topInset,
                    horizontalPadding + rightInset, verticalPadding + bottomInset);
            EditText input = focusedSettingsInput;
            if (input != null && input.hasFocus()) {
                view.post(() -> revealSettingsInput(input, 0L));
            }
            return windowInsets;
        });
        root.requestApplyInsets();
    }

    private void revealSettingsInput(EditText input, long delayMs) {
        input.postDelayed(() -> {
            if (settingsScroll == null || !input.hasFocus() || input != focusedSettingsInput) return;
            Rect field = new Rect();
            input.getDrawingRect(field);
            settingsScroll.offsetDescendantRectToMyCoords(input, field);
            int viewportTop = settingsScroll.getScrollY() + settingsScroll.getPaddingTop();
            int viewportBottom = settingsScroll.getScrollY() + settingsScroll.getHeight()
                    - settingsScroll.getPaddingBottom();
            int topPadding = dp(12);
            int bottomPadding = dp(24);
            int delta = KeyboardAvoidancePolicy.scrollDelta(field.top, field.bottom,
                    viewportTop, viewportBottom, topPadding, bottomPadding);
            if (delta != 0) settingsScroll.smoothScrollBy(0, delta);
        }, delayMs);
    }

    private LinearLayout.LayoutParams syncFieldLayoutParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        params.topMargin = dp(5);
        return params;
    }

    private LinearLayout makeSyncCard(String titleText, String description, int surface,
                                      int text, int muted) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        UiKit.styleCard(this, card, surface, 20, 1);
        if (!TextUtils.isEmpty(titleText)) {
            TextView title = new TextView(this);
            UiKit.styleTitle(title, text, 15);
            title.setText(titleText);
            card.addView(title);
        }
        if (!TextUtils.isEmpty(description)) {
            TextView body = new TextView(this);
            body.setText(description);
            body.setTextColor(muted);
            body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            body.setPadding(0, dp(5), 0, dp(10));
            card.addView(body);
        }
        return card;
    }

    private LinearLayout.LayoutParams syncCardLayoutParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(8);
        return params;
    }

    private void addSyncDetail(LinearLayout parent, String label, String value,
                               int text, int muted) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(this);
        name.setText(label);
        name.setTextColor(muted);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        row.addView(name, new LinearLayout.LayoutParams(0, dp(34), 1));
        TextView detail = new TextView(this);
        detail.setText(value);
        detail.setTextColor(text);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        detail.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        detail.setSingleLine(true);
        detail.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        row.addView(detail, new LinearLayout.LayoutParams(0, dp(34), 2));
        parent.addView(row);
    }

    private void addSyncActionButton(LinearLayout parent, String label, boolean destructive,
                                     int text, int accent, int accentContainer, int variant,
                                     Runnable action) {
        Button button = makeButton(label);
        int background = destructive
                ? (isDarkTheme(appTheme()) ? Color.rgb(86, 37, 38) : Color.rgb(255, 226, 225))
                : variant;
        int foreground = destructive
                ? (isDarkTheme(appTheme()) ? Color.rgb(255, 180, 178) : Color.rgb(150, 24, 27))
                : text;
        UiKit.styleButton(this, button, background, foreground, 14);
        button.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        params.topMargin = dp(6);
        parent.addView(button, params);
    }

    private String syncAvailabilityText(SyncAvailability availability) {
        if (availability == SyncAvailability.OFFLINE) return "离线";
        if (availability == SyncAvailability.SERVICE_UNAVAILABLE) return "服务暂不可用";
        if (availability == SyncAvailability.TOKEN_REQUIRED) return "需要重新开启";
        return "已连接";
    }

    private String formatSyncTime(long timestamp) {
        if (timestamp <= 0L) return "尚未成功同步";
        long minutes = Math.max(0L, (System.currentTimeMillis() - timestamp) / 60_000L);
        if (minutes < 1L) return "刚刚";
        if (minutes < 60L) return minutes + " 分钟前";
        long hours = minutes / 60L;
        if (hours < 24L) return hours + " 小时前";
        return hours / 24L + " 天前";
    }

    private void showSyncActionError(String code) {
        Toast.makeText(this, syncActionErrorMessage(code), Toast.LENGTH_LONG).show();
    }

    private String syncActionErrorMessage(String code) {
        String message;
        if ("OFFLINE".equals(code) || "CONNECTION_FAILED".equals(code)) {
            message = "网络不可用，请稍后重试";
        } else if ("DEVICE_FORBIDDEN".equals(code)) {
            message = "本机未登记或已被撤销，请点击同步刷新重新登记";
        } else if ("TOKEN_REQUIRED".equals(code) || "INVALID_SYNC_TOKEN".equals(code)
                || "AUTH_REQUIRED".equals(code)) {
            message = "同步凭据已失效，请重新输入账户信息开启同步";
        } else if ("INVALID_SERVER_URL".equals(code)) {
            message = "服务器地址必须是有效的 HTTPS 地址";
        } else if ("SERVICE_NOT_CONFIGURED".equals(code)) {
            message = "请先配置可用的同步服务器地址";
        } else if ("CONFIGURATION_CHANGED".equals(code)) {
            message = "同步配置正在自动应用，可稍后刷新重试";
        } else if ("SERVICE_UNAVAILABLE".equals(code) || "SYNC_FAILED".equals(code)
                || "REFRESH_FAILED".equals(code)) {
            message = "同步服务暂不可用，请稍后重试";
        } else if ("INTERNAL_ERROR".equals(code) || "internal_error".equals(code)) {
            message = "同步服务内部错误，请稍后重试";
        } else if ("CURRENT_DEVICE".equals(code)) {
            message = "不能删除本机设备";
        } else if ("DEVICE_NOT_FOUND".equals(code)) {
            message = "该设备已不存在，设备列表已刷新";
        } else if ("DEVICE_FORBIDDEN".equals(code)) {
            message = "当前设备没有删除权限，请重新开启同步后重试";
        } else if ("RATE_LIMITED".equals(code)) {
            message = "操作过于频繁，请稍后重试";
        } else if ("HTTP_401".equals(code)) {
            message = "同步服务拒绝了当前凭据（HTTP 401）";
        } else if ("HTTP_403".equals(code)) {
            message = "同步服务拒绝删除请求（HTTP 403）";
        } else if ("HTTP_404".equals(code) || "NOT_FOUND".equals(code)) {
            message = "当前同步服务未找到删除设备接口（HTTP 404）";
        } else if ("HTTP_405".equals(code)) {
            message = "当前同步服务不允许删除设备请求（HTTP 405）";
        } else if ("INVALID_RESPONSE".equals(code)) {
            message = "同步服务返回了无法识别的响应";
        } else {
            message = "同步请求失败（" + code + "）";
        }
        return message;
    }

    private void confirmDisableSync() {
        showModernConfirmDialog("关闭本机同步？",
                "只会清除本机同步凭据，书籍和本地阅读进度会保留。",
                "取消", "关闭", false, null, () -> syncCoordinator.disableSync(
                        result -> Toast.makeText(this, "本机同步已关闭",
                                Toast.LENGTH_SHORT).show()));
    }

    private void showSyncDevices(String configuredDeviceName) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        dialog.setContentView(new FrameLayout(this));
        AppDialogs.showCustom(dialog);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            AppDialogs.window(dialog);
        }
        SyncUiState state = syncCoordinator.state();
        if (state == null || !state.enabled) {
            List<SyncDevice> localDevices = new ArrayList<>();
            localDevices.add(syncCoordinator.localDevice(configuredDeviceName));
            renderSyncDevicesDialog(dialog, localDevices, false, null);
            return;
        }
        List<SyncDevice> cached = syncCoordinator.cachedDevices();
        List<SyncDevice> initialDevices = cached;
        if (initialDevices.isEmpty()) {
            initialDevices = new ArrayList<>();
            initialDevices.add(syncCoordinator.localDevice(configuredDeviceName));
        }
        renderSyncDevicesDialog(dialog, initialDevices, true, null);
        List<SyncDevice> fallbackDevices = initialDevices;
        syncCoordinator.loadDevices(result -> {
            if (!dialog.isShowing()) return;
            if (result.isSuccess()) {
                renderSyncDevicesDialog(dialog, result.value, false, null);
                return;
            }
            renderSyncDevicesDialog(dialog, fallbackDevices, false, result.errorCode);
        });
    }

    private void renderSyncDevicesDialog(Dialog dialog, List<SyncDevice> devices,
                                         boolean refreshing, String errorCode) {
        int theme = appTheme();
        boolean dark = isDarkTheme(theme);
        int surface = dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE;
        int variant = dark ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT;
        int text = textColor(theme);
        int muted = dark ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED;
        int accent = dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(20), dp(20), dp(14));
        UiKit.styleCard(this, card, surface, UiKit.DIALOG_RADIUS, 8);
        TextView title = new TextView(this);
        UiKit.styleTitle(title, text, 19);
        title.setText("设备管理");
        card.addView(title);
        TextView subtitle = new TextView(this);
        SyncUiState state = syncCoordinator.state();
        boolean syncEnabled = state != null && state.enabled;
        subtitle.setText(refreshing
                ? "正在读取设备信息…"
                : syncEnabled
                        ? "本机不可删除，其他设备可移除同步权限。"
                        : "尚未启动同步，仅显示同步设置中的当前设备。");
        subtitle.setTextColor(muted);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        subtitle.setPadding(0, dp(8), 0, dp(4));
        card.addView(subtitle);
        if (errorCode != null) {
            TextView error = new TextView(this);
            error.setText("设备信息刷新失败，显示最近一次结果。\n");
            error.setTextColor(dark ? Color.rgb(255, 180, 178) : Color.rgb(150, 24, 27));
            error.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            card.addView(error);
        }
        String currentId = syncCoordinator.deviceId();
        if (devices.isEmpty() && !refreshing) {
            TextView empty = new TextView(this);
            empty.setText("没有可管理的设备");
            empty.setTextColor(muted);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            empty.setPadding(0, dp(22), 0, dp(22));
            empty.setGravity(Gravity.CENTER);
            card.addView(empty);
        }
        for (SyncDevice device : devices) {
            addSyncDeviceRow(card, device, currentId, dark, variant, text, accent, dialog);
        }
        Button close = makeButton("关闭");
        UiKit.styleButton(this, close,
                dark ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER, accent, 14);
        close.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        closeLp.topMargin = dp(12);
        card.addView(close, closeLp);
        AppDialogs.customContent(dialog,card);
    }

    private void addSyncDeviceRow(LinearLayout card, SyncDevice device, String currentId,
                                  boolean dark, int variant, int text, int accent, Dialog dialog) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(4), dp(6), dp(4));
        row.setBackground(UiKit.interactive(this, variant, 14, UiKit.withAlpha(accent, 28)));
        TextView name = new TextView(this);
        name.setText(TextUtils.isEmpty(device.deviceName) ? "未设置设备名称" : device.deviceName);
        name.setTextColor(text);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0, dp(48), 1));
        boolean local = device.deviceId.equals(currentId);
        if (local) {
            TextView localLabel = new TextView(this);
            localLabel.setText("本机");
            localLabel.setTextColor(accent);
            localLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            localLabel.setGravity(Gravity.CENTER);
            row.addView(localLabel, new LinearLayout.LayoutParams(dp(56), dp(48)));
        } else if (!device.revoked) {
            Button remove = makeButton("删除");
            UiKit.styleButton(this, remove,
                    dark ? Color.rgb(86, 37, 38) : Color.rgb(255, 226, 225),
                    dark ? Color.rgb(255, 180, 178) : Color.rgb(150, 24, 27), 12);
            remove.setOnClickListener(v -> confirmRevokeDevice(device, () -> {
                if (dialog.isShowing()) {
                    renderSyncDevicesDialog(dialog, syncCoordinator.cachedDevices(), false, null);
                }
            }));
            row.addView(remove, new LinearLayout.LayoutParams(dp(64), dp(48)));
        }
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        rowLp.topMargin = dp(6);
        card.addView(row, rowLp);
    }

    private void confirmRevokeDevice(SyncDevice device, Runnable onRevoked) {
        showModernConfirmDialog("删除“" + device.deviceName + "”？",
                "删除后，该设备将失去同步权限，需要重新输入账户信息才能再次同步。",
                "取消", "删除", true, null, () -> syncCoordinator.revokeDevice(
                        device.deviceId, result -> {
                            if (result.isSuccess()) {
                                Toast.makeText(this, "设备已移除", Toast.LENGTH_SHORT).show();
                                if (onRevoked != null) onRevoked.run();
                            } else {
                                showSyncActionError(result.errorCode);
                            }
                        }));
    }

    private void renderReadingSettings(int surface, int text,
                                       int muted, int accent, int accentContainer) {
        if (settingsContent == null || settingsScroll == null) return;
        boolean dark = isDarkTheme(appTheme());
        settingsContent.removeAllViews();
        LinearLayout keepAwake = createSettingsSection("阅读时锁屏",
                "开启后阻止系统在阅读期间自动锁屏，离开阅读页后恢复系统行为。", surface, text, muted);
        // Match the dark-mode thumb to the inner rounded surface used by the
        // font selector, rather than the lighter control-container background.
        int switchThumbColor = dark ? surface : Color.WHITE;
        int switchEnabledTrackColor = dark
                ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER;
        int switchDisabledTrackColor = dark
                ? UiKit.DARK_SWITCH_DISABLED_TRACK : UiKit.LIGHT_SWITCH_DISABLED_TRACK;
        FrameLayout keepToggle = makeSettingsSwitchControl(readingKeepScreenOn(),
                switchThumbColor, switchEnabledTrackColor, switchDisabledTrackColor);
        keepToggle.setContentDescription("阅读时锁屏");
        keepToggle.setOnClickListener(v -> {
            boolean enabled = !readingKeepScreenOn();
            setReadingKeepScreenOn(enabled);
            styleSettingsSwitchControl(keepToggle, enabled, switchEnabledTrackColor,
                    switchDisabledTrackColor);
        });
        settingsControl(keepAwake).addView(keepToggle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        settingsContent.addView(keepAwake, settingsSectionLayoutParams());

        LinearLayout autoPage = createSettingsSection("自动翻页（秒）",
                "设置顶部自动翻页按钮开启后的翻页间隔；开启状态不会保存。", surface, text, muted);
        TextView autoPageValue = new TextView(this);
        autoPageValue.setText(String.valueOf(readingAutoPageInterval()));
        addStepper(settingsControl(autoPage), "−", "+", autoPageValue, false,
                () -> {
                    int interval = Math.max(AutoPageOptions.MIN_SECONDS,
                            readingAutoPageInterval() - 1);
                    setReadingAutoPageInterval(interval);
                    autoPageValue.setText(String.valueOf(interval));
                }, () -> {
                    int interval = Math.min(AutoPageOptions.MAX_SECONDS,
                            readingAutoPageInterval() + 1);
                    setReadingAutoPageInterval(interval);
                    autoPageValue.setText(String.valueOf(interval));
                }, text, accent, accentContainer, surface);
        settingsContent.addView(autoPage, settingsSectionLayoutParams());

        LinearLayout sensitivity = createSettingsSection("触摸灵敏度",
                "调整点击区域和滑动翻页的触发阈值。", surface, text, muted);
        addChoiceButtons(settingsControl(sensitivity), new String[]{"高", "中", "低"},
                new int[]{SENSITIVITY_HIGH, SENSITIVITY_STANDARD, SENSITIVITY_LOW},
                readingSensitivity(), this::setReadingSensitivity,
                text, accent, accentContainer, surface);
        settingsContent.addView(sensitivity, settingsSectionLayoutParams());

        LinearLayout font = createSettingsSection("字体",
                "选择本机系统可用的正文视觉字体。", surface, text, muted);
        addChoiceDropdown(settingsControl(font), new String[]{"系统", "黑体", "宋体", "仿宋", "等宽"},
                new int[]{0, 3, 1, 4, 2}, readingFontFamily(), this::setReadingFontFamily,
                text, surface);
        settingsContent.addView(font, settingsSectionLayoutParams());

        LinearLayout fontSize = createSettingsSection("字号",
                "与阅读页的 A− / A+ 使用相同的两级字号调整。", surface, text, muted);
        TextView fontSizeValue = new TextView(this);
        fontSizeValue.setText(getString(R.string.font_size_value, Math.round(readingFontSize())));
        addStepper(settingsControl(fontSize), "A−", "A+", fontSizeValue, true,
                () -> {
                    float size = ReaderSettingsOptions.normalizeFontSize(
                            readingFontSize() - 2f);
                    setReadingFontSize(size);
                    fontSizeValue.setText(getString(
                            R.string.font_size_value, Math.round(size)));
                }, () -> {
                    float size = ReaderSettingsOptions.normalizeFontSize(
                            readingFontSize() + 2f);
                    setReadingFontSize(size);
                    fontSizeValue.setText(getString(
                            R.string.font_size_value, Math.round(size)));
                }, text, accent, accentContainer, surface);
        settingsContent.addView(fontSize, settingsSectionLayoutParams());

        LinearLayout lineSpacing = createSettingsSection("行间距",
                "调整正文行与行之间的留白。", surface, text, muted);
        TextView spacingValue = new TextView(this);
        spacingValue.setText(getString(R.string.percent_value,
                Math.round(readingLineSpacingRatio() * 100f)));
        spacingValue.setTextColor(accent);
        spacingValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        spacingValue.setGravity(Gravity.CENTER);
        spacingValue.setIncludeFontPadding(false);
        LinearLayout spacingControl = new LinearLayout(this);
        spacingControl.setOrientation(LinearLayout.HORIZONTAL);
        spacingControl.setGravity(Gravity.CENTER_VERTICAL);
        spacingControl.setBackground(UiKit.rounded(this, surface, 14));
        LinearLayout.LayoutParams spacingValueLp = new LinearLayout.LayoutParams(
                dp(48), ViewGroup.LayoutParams.MATCH_PARENT);
        spacingControl.addView(spacingValue, spacingValueLp);
        SeekBar spacingSeek = new SeekBar(this);
        int minSpacingPercent = Math.round(ReaderSettingsOptions.MIN_LINE_SPACING * 100f);
        int maxSpacingPercent = Math.round(ReaderSettingsOptions.MAX_LINE_SPACING * 100f);
        spacingSeek.setMax(maxSpacingPercent - minSpacingPercent);
        spacingSeek.setProgress(Math.round(readingLineSpacingRatio() * 100f)
                - minSpacingPercent);
        spacingSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int spacingPercent = minSpacingPercent + progress;
                setReadingLineSpacingRatio(spacingPercent / 100f);
                spacingValue.setText(getString(R.string.percent_value, spacingPercent));
            }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        spacingControl.addView(spacingSeek, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        settingsControl(lineSpacing).addView(spacingControl, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        settingsContent.addView(lineSpacing, settingsSectionLayoutParams());
        settingsScroll.scrollTo(0, 0);
    }

    private LinearLayout createSettingsSection(String titleText, String description,
                                               int surface, int text, int muted) {
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.HORIZONTAL);
        section.setGravity(Gravity.CENTER_VERTICAL);
        section.setPadding(dp(8), dp(8), dp(8), dp(8));
        UiKit.styleCard(this, section, surface, 20, 1);
        LinearLayout details = new LinearLayout(this);
        details.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText(titleText);
        UiKit.styleTitle(title, text, 14);
        details.addView(title);
        TextView body = new TextView(this);
        body.setText(description);
        body.setTextColor(muted);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        body.setLineSpacing(dp(2),1f);
        body.setPadding(0, dp(3), dp(6), 0);
        details.addView(body);
        section.addView(details, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout control = new LinearLayout(this);
        control.setOrientation(LinearLayout.VERTICAL);
        control.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        control.setPadding(dp(4), dp(4), dp(4), dp(4));
        UiKit.styleCard(this, control,
                isDarkTheme(appTheme()) ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT,
                14, 0);
        section.addView(control, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        section.setTag(control);
        section.setMinimumHeight(dp(88));return section;
    }

    private LinearLayout settingsControl(LinearLayout section) {
        return (LinearLayout) section.getTag();
    }

    private LinearLayout.LayoutParams settingsSectionLayoutParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        return lp;
    }

    private Button makeSettingsToggleButton(boolean enabled, int text, int accent,
                                            int accentContainer, int surface) {
        Button button = makeButton("");
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        button.setGravity(Gravity.CENTER);
        button.setPadding(0, 0, 0, 0);
        styleSettingsToggleButton(button, enabled, text, accent, accentContainer, surface);
        return button;
    }

    private void styleSettingsToggleButton(Button button, boolean enabled, int text, int accent,
                                           int accentContainer, int surface) {
        button.setText(enabled ? "开启" : "关闭");
        UiKit.styleButton(this, button, enabled ? accentContainer : surface,
                enabled ? accent : text, 14);
    }

    private FrameLayout makeSettingsSwitchControl(boolean enabled, int thumbColor,
                                                  int enabledTrackColor,
                                                  int disabledTrackColor) {
        FrameLayout toggle = new FrameLayout(this);
        toggle.setClickable(true);
        View thumb = new View(this);
        thumb.setBackground(UiKit.rounded(this, thumbColor, 15));
        toggle.setTag(thumb);
        toggle.addView(thumb);
        styleSettingsSwitchControl(toggle, enabled, enabledTrackColor, disabledTrackColor);
        toggle.post(() -> styleSettingsSwitchControl(toggle, enabled,
                enabledTrackColor, disabledTrackColor));
        return toggle;
    }

    private void styleSettingsSwitchControl(FrameLayout toggle, boolean enabled,
                                            int enabledTrackColor,
                                            int disabledTrackColor) {
        toggle.setBackground(UiKit.rounded(this,
                enabled ? enabledTrackColor : disabledTrackColor, 18));
        View thumb = (View) toggle.getTag();
        int thumbWidth = toggle.getWidth() > 0
                ? Math.max(dp(30), (toggle.getWidth() - dp(6)) / 2) : dp(56);
        FrameLayout.LayoutParams thumbLp = new FrameLayout.LayoutParams(thumbWidth, dp(30),
                Gravity.CENTER_VERTICAL | (enabled ? Gravity.END : Gravity.START));
        thumbLp.leftMargin = dp(3);
        thumbLp.rightMargin = dp(3);
        thumb.setLayoutParams(thumbLp);
    }

    private void addChoiceButtons(LinearLayout parent, String[] labels, int[] values,
                                  int selectedValue, ChoiceListener onSelected, int text,
                                  int accent, int accentContainer, int surface) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        List<Button> buttons = new ArrayList<>();
        LinearLayout row = null;
        for (int i = 0; i < labels.length; i++) {
            if (i % 3 == 0) {
                row = new AdaptiveRow(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(2), dp(2), dp(2), dp(2));
                row.setBackground(UiKit.rounded(this, surface, 14));
                if (i > 0) {
                    LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rowLp.topMargin = dp(8);
                    group.addView(row, rowLp);
                } else {
                    group.addView(row, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
            int value = values[i];
            boolean selected = value == selectedValue;
            Button button = makeButton(labels[i]);
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            UiKit.styleButton(this, button, selected ? accentContainer : Color.TRANSPARENT,
                    selected ? accent : text, 14);
            buttons.add(button);
            button.setOnClickListener(v -> {
                onSelected.accept(value);
                for (int index = 0; index < buttons.size(); index++) {
                    boolean active = values[index] == value;
                    UiKit.styleButton(this, buttons.get(index),
                            active ? accentContainer : Color.TRANSPARENT,
                            active ? accent : text, 14);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1);
            if (i % 3 > 0) lp.leftMargin = dp(3);
            row.addView(button, lp);
        }
        parent.addView(group, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void addChoiceDropdown(LinearLayout parent, String[] labels, int[] values,
                                   int selectedValue, ChoiceListener onSelected,
                                   int text, int surface) {
        int selectedIndex = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == selectedValue) {
                selectedIndex = i;
                break;
            }
        }
        final int[] selectedPosition = {selectedIndex};
        Button selector = makeButton(labels[selectedIndex]);
        selector.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        selector.setGravity(Gravity.CENTER);
        selector.setIncludeFontPadding(false);
        selector.setPadding(0, 0, 0, 0);
        UiKit.styleButton(this, selector, surface, text, 14);
        selector.setOnClickListener(v -> {
            LinearLayout menu = new LinearLayout(this);
            menu.setOrientation(LinearLayout.VERTICAL);
            menu.setPadding(dp(2), dp(2), dp(2), dp(2));
            int popupWidth = Math.min(getResources().getDisplayMetrics().widthPixels-dp(32),Math.max(selector.getWidth(),dp(200)));
            PopupWindow popup = new PopupWindow(menu, popupWidth,
                    ViewGroup.LayoutParams.WRAP_CONTENT, true);
            popup.setBackgroundDrawable(UiKit.rounded(this, surface, 14));
            popup.setOutsideTouchable(true);
            popup.setElevation(dp(8));
            int accent = isDarkTheme(appTheme()) ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT;
            for (int i = 0; i < labels.length; i++) {
                int position = i;
                LinearLayout option = new LinearLayout(this);
                option.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                option.setPadding(dp(12), 0, dp(8), 0);
                option.setBackground(UiKit.interactive(this, surface, 12,
                        UiKit.withAlpha(accent, 24)));

                TextView label = new TextView(this);
                label.setText(labels[i]);
                label.setTextColor(text);
                label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                label.setGravity(Gravity.CENTER);
                label.setIncludeFontPadding(false);
                option.addView(label, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                if (i == selectedPosition[0]) {
                    TextView check = new TextView(this);
                    check.setText("✓");
                    check.setTextColor(accent);
                    check.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                    check.setGravity(Gravity.CENTER);
                    check.setIncludeFontPadding(false);
                    LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    checkLp.leftMargin = dp(4);
                    option.addView(check, checkLp);
                }
                option.setOnClickListener(ignored -> {
                    selectedPosition[0] = position;
                    selector.setText(labels[position]);
                    onSelected.accept(values[position]);
                    popup.dismiss();
                });
                menu.addView(option, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
            }
            popup.showAsDropDown(selector, 0, dp(4));
        });
        parent.addView(selector, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
    }

    private void addStepper(LinearLayout parent, String minusLabel, String plusLabel,
                            TextView valueView, boolean fontSizeControl,
                            Runnable onMinus, Runnable onPlus,
                            int text, int accent, int accentContainer, int surface) {
        LinearLayout row = new AdaptiveRow(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        View minus;
        if (fontSizeControl) {
            Button button = makeButton(minusLabel);
            UiKit.styleButton(this, button, surface, text, 10);
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            button.setContentDescription("减小字号");
            button.setGravity(Gravity.CENTER);
            button.setIncludeFontPadding(false);
            button.setPadding(0, 0, 0, 0);
            button.setOnClickListener(v -> onMinus.run());
            minus = button;
        } else {
            ImageButton button = makeIconButton();
            button.setImageResource(R.drawable.ic_step_minus);
            button.setContentDescription("减少自动翻页间隔");
            UiKit.styleIconButton(this, button, text, surface, 10);
            button.setPadding(dp(6), dp(6), dp(6), dp(6));
            button.setOnClickListener(v -> onMinus.run());
            minus = button;
        }
        row.addView(minus, new LinearLayout.LayoutParams(0, dp(48), 1));

        valueView.setGravity(Gravity.CENTER);
        valueView.setTextColor(accent);
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);valueView.setMinWidth(dp(48));
        valueView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        valueView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        valueView.setBackground(UiKit.rounded(this, accentContainer, 14));
        row.addView(valueView, valueLp);

        View plus;
        if (fontSizeControl) {
            Button button = makeButton(plusLabel);
            UiKit.styleButton(this, button, surface, text, 10);
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            button.setContentDescription("增大字号");
            button.setGravity(Gravity.CENTER);
            button.setIncludeFontPadding(false);
            button.setPadding(0, 0, 0, 0);
            button.setOnClickListener(v -> onPlus.run());
            plus = button;
        } else {
            ImageButton button = makeIconButton();
            button.setImageResource(R.drawable.ic_step_plus);
            button.setContentDescription("增加自动翻页间隔");
            UiKit.styleIconButton(this, button, text, surface, 10);
            button.setPadding(dp(6), dp(6), dp(6), dp(6));
            button.setOnClickListener(v -> onPlus.run());
            plus = button;
        }
        row.addView(plus, new LinearLayout.LayoutParams(0, dp(48), 1));
        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar seekBar) { }
    }

    private interface ChoiceListener {
        void accept(int value);
    }

    private void returnToSearchPage() {
        if (currentBook == null || searchSession == null) return;
        saveCurrentProgress();
        flushReaderCacheWrite();
        cancelReaderPipelineWork();
        releasePageSnapshot();
        restorePrimaryReadingPosition();
        temporarySearchReading = false;
        searchOpen = true;
        showSearchPage();
    }

    private void restorePrimaryReadingPosition() {
        if (currentBook == null || searchSession == null) return;
        currentBook.offset = searchSession.returnOffset;
        currentBook.progress = searchSession.returnProgress;
        currentBook.updatedAt = searchSession.returnUpdatedAt;
        saveBooks();
    }

    private boolean isSearchKeyboardVisible(View view) {
        WindowInsets insets = view.getRootWindowInsets();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets != null && insets.isVisible(WindowInsets.Type.ime());
        }
        if (insets != null && insets.getSystemWindowInsetBottom() > insets.getStableInsetBottom()) {
            return true;
        }
        View decor = view.getRootView();
        Rect visible = new Rect();
        decor.getWindowVisibleDisplayFrame(visible);
        int[] location = new int[2];
        decor.getLocationOnScreen(location);
        return location[1] + decor.getHeight() - visible.bottom > dp(80);
    }

    private void dismissSearchKeyboard(View view) {
        UiKit.hideKeyboard(view);
        View focused = getCurrentFocus();
        if (focused instanceof EditText) focused.clearFocus();
    }

    private ScrollView makeSearchResultsScroll() {
        return new ScrollView(this) {
            private final GestureDetector keyboardTaps = new GestureDetector(MainActivity.this,
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override public boolean onSingleTapUp(MotionEvent event) { return true; }
                    });
            private boolean startedWithKeyboard;

            {
                keyboardTaps.setOnDoubleTapListener(null);
            }

            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    startedWithKeyboard = isSearchKeyboardVisible(this);
                }
                if (startedWithKeyboard && keyboardTaps.onTouchEvent(event)) {
                    // Cancel the row's press before this tap dismisses the keyboard.
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    dismissSearchKeyboard(this);
                    return true;
                }
                return super.dispatchTouchEvent(event) || startedWithKeyboard;
            }
        };
    }

    private void showSearchPage() {
        disableAutoPage();
        applyKeepScreenOn(false);
        if (currentBook == null) return;
        Book book = currentBook;
        SearchSession restoredSession = searchSession;
        int restoredScrollY = restoredSession == null ? 0 : restoredSession.resultScrollY;
        int theme = appTheme();
        applyWindowColors(theme);

        int bg = backgroundColor(theme);
        int fg = textColor(theme);
        boolean dark = isDarkTheme(theme);
        int muted = dark ? UiKit.DARK_MUTED : UiKit.LIGHT_MUTED;
        int surface = dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE;
        int surfaceVariant = dark ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT;
        int accent = dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT;
        int accentContainer = dark ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFocusableInTouchMode(true);
        root.setBackgroundColor(bg);
        int horizontalPadding = dp(20);
        int topPadding = dp(16);
        int bottomPadding = dp(12);
        root.setPadding(horizontalPadding, topPadding, horizontalPadding, bottomPadding);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets occupied = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(horizontalPadding + occupied.left, topPadding + occupied.top,
                        horizontalPadding + occupied.right, bottomPadding + occupied.bottom);
            } else {
                view.setPadding(horizontalPadding + insets.getSystemWindowInsetLeft(),
                        topPadding + insets.getSystemWindowInsetTop(),
                        horizontalPadding + insets.getSystemWindowInsetRight(),
                        bottomPadding + insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton back = makeIconButton();
        back.setImageResource(R.drawable.ic_arrow_back);
        UiKit.styleIconButton(this, back, fg, surfaceVariant, 16);
        back.setContentDescription("返回阅读");
        back.setOnClickListener(v -> onBackPressed());
        top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));

        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        input.setTextColor(fg);
        input.setHintTextColor(muted);
        input.setHint("搜索本书");
        input.setBackground(UiKit.roundedStroke(this, surface,
                UiKit.withAlpha(muted, 80), 17, 1));
        input.setPadding(dp(16), 0, dp(16), 0);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        if (searchSession != null && searchSession.book == book) {
            input.setText(searchSession.query);
            input.setSelection(input.length());
        }
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0, dp(52), 1);
        inputLp.leftMargin = dp(10);
        top.addView(input, inputLp);

        root.addView(top);

        TextView status = new TextView(this);
        status.setVisibility(View.GONE);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        status.setTextColor(fg);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(14), dp(6), dp(14), dp(6));
        status.setBackground(UiKit.rounded(this, UiKit.withAlpha(surfaceVariant, 220), 16));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        LinearLayout results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        Button continueFromStart = makeButton(getString(R.string.search_wrap_action));
        UiKit.styleButton(this, continueFromStart, accentContainer, accent, 16);
        continueFromStart.setVisibility(View.GONE);
        continueFromStart.setOnClickListener(v -> continueSearchFromBeginning(
                results, status, continueFromStart));

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.addView(results, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams footer = new LinearLayout.LayoutParams(-2, dp(48));
        footer.gravity = Gravity.CENTER_HORIZONTAL;
        list.addView(continueFromStart, footer);
        ScrollView resultScroll = makeSearchResultsScroll();
        resultScroll.setClipToPadding(false);
        resultScroll.addView(list);

        FrameLayout resultsArea = new FrameLayout(this);
        LinearLayout.LayoutParams resultsAreaSize = new LinearLayout.LayoutParams(-1, 0, 1);
        resultsAreaSize.topMargin = dp(10);
        root.addView(resultsArea, resultsAreaSize);
        resultsArea.addView(resultScroll, new FrameLayout.LayoutParams(-1, -1));
        resultsArea.addView(status, new FrameLayout.LayoutParams(-2, -2,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        status.addOnLayoutChangeListener((view, left, topEdge, right, bottom, oldLeft, oldTop,
                                          oldRight, oldBottom) -> {
            // Let the last row or action scroll above the summary.
            int clearance = bottom - topEdge + dp(8);
            if (resultScroll.getPaddingBottom() != clearance) {
                resultScroll.setPadding(0, 0, 0, clearance);
            }
        });

        UiKit.SearchAction runSearch = fromBeginning -> {
            startBookSearch(input, results, status, continueFromStart, book, fromBeginning);
            resultScroll.scrollTo(0, 0);
        };
        UiKit.addSearchActions(top, dark, runSearch);
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch.start(false);
                return true;
            }
            return false;
        });
        setContentView(root);
        root.requestApplyInsets();
        resultScroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
            if (!searchOpen || searchSession == null || !view.isAttachedToWindow()) return;
            searchSession.resultScrollY = y;
            int viewportBottom = y + resultScroll.getHeight()
                    - resultScroll.getPaddingBottom();
            int remaining = list.getBottom() - viewportBottom;
            if (remaining <= dp(24)) {
                loadNextSearchBatch(results, status, continueFromStart);
            }
        });
        renderSearchSession(results, status, continueFromStart, true);
        if (restoredScrollY > 0) {
            resultScroll.getViewTreeObserver().addOnPreDrawListener(
                    new ViewTreeObserver.OnPreDrawListener() {
                        @Override public boolean onPreDraw() {
                            resultScroll.getViewTreeObserver().removeOnPreDrawListener(this);
                            if (searchOpen && restoredSession == searchSession
                                    && resultScroll.isAttachedToWindow()) {
                                resultScroll.scrollTo(0, restoredScrollY);
                            }
                            return true;
                        }
                    });
        }
    }

    private void startBookSearch(EditText input, LinearLayout results, TextView status,
                                 Button continueFromStart, Book book, boolean fromBeginning) {
        searches.cancel();
        searchSession = null;
        results.removeAllViews();
        continueFromStart.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        String keyword = SearchTextRules.normalize(input.getText().toString());
        int count = SearchTextRules.characterCount(keyword);
        if (count < 2) {
            status.setText("关键词至少需要 2 个字符");
            return;
        }
        if (count > 32) {
            status.setText(R.string.search_keyword_too_long);
            return;
        }
        long startOffset = ReaderTextSearch.startOffset(fromBeginning,
                book.offset, book.fileSize);
        dismissSearchKeyboard(input);
        searchSession = new SearchSession(book, keyword, startOffset, book.fileSize);
        loadNextSearchBatch(results, status, continueFromStart);
    }

    private void continueSearchFromBeginning(LinearLayout results, TextView status,
                                            Button continueFromStart) {
        if (!searches.wrap(searchSession)) return;
        loadNextSearchBatch(results, status, continueFromStart);
    }

    private void loadNextSearchBatch(LinearLayout results, TextView status,
                                     Button continueFromStart) {
        SearchSession session = searchSession;
        if (session == null || session.loading || session.complete
                || session.needsWrapConfirmation || !searchOpen) {
            return;
        }
        searches.load(session, (completed, batch, error) -> {
            if (!searchOpen || searchSession != completed || currentBook != completed.book) return;
            if (error != null) {
                status.setText(R.string.search_failed);
                return;
            }
            for (SearchResult result : batch.results) results.addView(makeSearchResultRow(result, completed));
            renderSearchSession(results, status, continueFromStart, false);
        });
        renderSearchSession(results, status, continueFromStart, false);
    }

    private void renderSearchSession(LinearLayout results, TextView status,
                                     Button continueFromStart, boolean rebuildResults) {
        SearchSession session = searchSession;
        continueFromStart.setVisibility(View.GONE);
        if (session == null) return;
        if (rebuildResults) {
            results.removeAllViews();
            for (SearchResult result : session.results) {
                results.addView(makeSearchResultRow(result, session));
            }
        }
        status.setVisibility(View.VISIBLE);
        continueFromStart.setVisibility(session.needsWrapConfirmation ? View.VISIBLE : View.GONE);
        if (session.loading) {
            status.setText(R.string.search_loading);
            return;
        }
        boolean reachedEnd = session.needsWrapConfirmation || session.complete;
        int count = session.results.size();
        String summary = getString(reachedEnd ? R.string.search_complete : R.string.search_loaded, count);
        if (summary.length() > 15) {
            summary = getString(reachedEnd ? R.string.search_complete_short
                    : R.string.search_loaded_short, count);
        }
        status.setText(summary);
    }

    private View makeSearchResultRow(SearchResult result, SearchSession session) {
        boolean dark = isDarkTheme(appTheme());
        int surface = dark ? UiKit.DARK_SURFACE : UiKit.LIGHT_SURFACE;
        int accent = dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT;
        TextView row = new TextView(this);
        double progress = session.fileSize > 0 ? result.offset / (double) session.fileSize : 0;
        row.setText(UiKit.searchResultLabel(progress, result.snippet, result.firstMatch,
                session.pattern, dark));
        row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        row.setTextColor(textColor(appTheme()));
        row.setLineSpacing(dp(4), 1f);
        row.setPadding(dp(16), dp(16), dp(16), dp(16));
        row.setBackground(UiKit.interactive(this, surface, 18, UiKit.withAlpha(accent, 26)));
        row.setClipToOutline(true);
        row.setOnClickListener(v -> {
            if (isSearchKeyboardVisible(v)) {
                dismissSearchKeyboard(v);
                return;
            }
            openSearchResult(session.book, result.offset);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    private CharSequence readerDisplayText(String text, Book book) {
        if (temporarySearchReading && searchSession != null && searchSession.book == book) {
            return highlightSearchKeyword(text, searchSession.query, appTheme());
        }
        return text;
    }

    private CharSequence highlightSearchKeyword(String text, String query, int theme) {
        if (TextUtils.isEmpty(text) || TextUtils.isEmpty(query)) return text;
        SpannableString highlighted = new SpannableString(text);
        int color = isDarkTheme(theme)
                ? Color.rgb(126, 92, 0) : Color.rgb(255, 224, 130);
        java.util.regex.Matcher matches = SearchTextRules.pattern(query).matcher(text);
        while (matches.find()) {
            highlighted.setSpan(new BackgroundColorSpan(color), matches.start(), matches.end(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return highlighted;
    }

    private void openSearchResult(Book book, long offset) {
        searches.cancel();
        searchOpen = false;
        temporarySearchReading = true;
        book.offset = Math.max(0L, Math.min(offset, Math.max(0L, book.fileSize)));
        book.progress = book.fileSize <= 0 ? 0f : book.offset / (float) book.fileSize;
        showReader(book);
    }

    private boolean handlePageSwipe(float dx, float dy) {
        boolean isHorizontalSwipe = Math.abs(dx) >= dp(swipeThresholdDp())
                && Math.abs(dx) > dy * 1.2f;
        if (!isHorizontalSwipe) return false;
        if (dx > 0) {
            pageBackward();
        } else {
            pageForward();
        }
        return true;
    }

    private int tapToleranceDp() {
        if (currentBook == null) return 16;
        return ReaderDisplayPolicy.tapToleranceDp(readingSensitivity());
    }

    private int swipeThresholdDp() {
        if (currentBook == null) return 72;
        return ReaderDisplayPolicy.swipeThresholdDp(readingSensitivity());
    }

    private boolean handleReaderTap(float x) {
        if (readerScroll == null || readerScroll.getWidth() <= 0) return false;
        float ratio = x / readerScroll.getWidth();
        if (ratio >= 0.30f && ratio < 0.60f) {
            showReaderMenus();
            return true;
        }
        if (currentBook == null || !currentBook.pageMode) return false;
        if (ratio < 0.30f) {
            pageBackward();
        } else {
            pageForward();
        }
        return true;
    }

    private void loadCacheWindowAtProgress(float progress) {
        if (currentBook == null) return;
        if (syncCoordinator.isPreparing(currentBook.id)) return;
        long size = Math.max(1L, currentBook.fileSize);
        loadCacheWindowAtOffset((long) (Math.max(0f, Math.min(1f, progress)) * size));
    }

    private void loadCacheWindowAtOffset(long targetOffset) {
        loadCacheWindowAtOffset(targetOffset, false);
    }

    private void loadCacheWindowAtOffset(long targetOffset, boolean tryPersistentCache) {
        if (currentBook == null) return;
        long requestId = cancelReaderPipelineWork();
        preferredPageRefillDirection = PAGE_DIRECTION_NONE;
        readerPageWindow.clear();
        Book book = currentBook;
        loadingChunk = true;
        // Freeze progress only for an explicit seek/open until its initial page window is ready.
        suppressProgressSave = true;
        readerTasks.io.execute(() -> {
            if (requestId != readerTasks.loadGeneration()) return;
            CacheWindowLoad load = null;
            Exception error = null;
            try {
                if (tryPersistentCache) {
                    load = prepareReaderCacheRestore(book, targetOffset);
                }
                if (load == null) load = prepareCacheWindowLoad(book, targetOffset);
            } catch (Exception e) {
                error = e;
            }
            if (requestId != readerTasks.loadGeneration()) return;
            CacheWindowLoad finalLoad = load;
            Exception finalError = error;
            mainHandler.post(() -> {
                if (requestId != readerTasks.loadGeneration() || currentBook != book) return;
                if (finalError != null) {
                    loadingChunk = false;
                    suppressProgressSave = false;
                    Toast.makeText(this, "打开失败：" + finalError.getMessage(), Toast.LENGTH_LONG).show();
                    return;
                }
                applyCacheWindowLoad(book, finalLoad, !tryPersistentCache);
            });
        });
    }

    /** Invalidates both asynchronous reader pipelines as one lifecycle operation. */
    private long cancelReaderPipelineWork() {
        long requestId = readerTasks.cancel();
        cacheStackGeneration++;
        loadingBackwardSegment = false;
        loadingForwardSegment = false;
        loadingReaderPages = false;
        resettingReaderPages = false;
        loadingChunk = false;
        suppressProgressSave = false;
        return requestId;
    }

    private CacheWindowLoad prepareCacheWindowLoad(Book book, long targetOffset) throws Exception {
        File file = new File(book.path);
        long fileSize = file.length();
        long clampedTarget = fileSize <= 0
                ? 0L
                : Math.max(0L, Math.min(targetOffset, fileSize - 1L));
        requestBookIndex(book, fileSize);
        long windowStart = hasBookIndex(book, fileSize)
                ? indexedReadableOffset(book, file,
                        Math.max(0L, clampedTarget - CACHE_SEGMENT_BYTES))
                : findReadableOffset(file,
                        Math.max(0L, clampedTarget - CACHE_SEGMENT_BYTES),
                        book.encoding);
        ArrayList<CacheSegment> initialSegments = new ArrayList<>(2);
        CacheSegment first = readCachedSegment(
                file, windowStart, CACHE_SEGMENT_BYTES, book.encoding);
        if (first.bytesRead > 0) initialSegments.add(first);
        long secondStart = first.endOffset();
        if (secondStart < fileSize) {
            CacheSegment second = readCachedSegment(
                    file, secondStart, CACHE_SEGMENT_BYTES, book.encoding);
            if (second.bytesRead > 0) initialSegments.add(second);
        }
        CacheCombineStack combineStack =
                new CacheCombineStack(CACHE_SEGMENT_BYTES, CACHE_REFILL_RATIO,
                        charsetFor(book.encoding));
        combineStack.reset(initialSegments);
        CombinedCacheSnapshot combined = combineStack.snapshot();
        if (!combined.isWithinFile(fileSize)
                || (fileSize > 0L && !ReaderPosition.cacheCoversOffset(
                        fileSize, combined.offset, combined.bytesRead, clampedTarget))) {
            throw new IOException("读取窗口未覆盖目标位置或字节映射不一致");
        }
        return new CacheWindowLoad(fileSize, clampedTarget, combineStack, combined);
    }

    private void applyCacheWindowLoad(Book book, CacheWindowLoad load,
                                      boolean formalPositionChange) {
        if (load == null || readerText == null || readerScroll == null) return;
        book.fileSize = load.fileSize;
        currentCombineStack = load.combineStack;
        currentCache = load.cache;
        if (formalPositionChange && !temporarySearchReading) {
            applyFormalProgress(book, load.targetOffset, null);
        } else {
            book.offset = load.targetOffset;
            book.progress = load.fileSize <= 0 ? 0f
                    : load.targetOffset / (float) load.fileSize;
        }
        pageStateGeneration++;
        requestReaderPageWindow(book, load.cache, load.targetOffset);
        saveBooks();
        if (!temporarySearchReading) {
            saveReaderCache(book, load);
        }
        updateProgressText();
        if (seekBar != null && !seekTracking) {
            seekBar.setProgress((int) (book.progress * 1000f));
        }
    }

    private CacheWindowLoad prepareReaderCacheRestore(Book book, long requestedOffset) {
        ReaderCache cache = readReaderCache(book);
        if (cache == null) return null;
        Charset charset = charsetFor(book.encoding);
        CombinedCacheSnapshot cachedWindow = new CombinedCacheSnapshot(
                cache.windowStart, cache.text, cache.bytesRead,
                ByteOffsetMap.create(cache.text, charset));
        if (!cachedWindow.isWithinFile(cache.fileSize)) return null;
        CacheCombineStack combineStack =
                new CacheCombineStack(CACHE_SEGMENT_BYTES, CACHE_REFILL_RATIO, charset);
        combineStack.resetFromCombined(cachedWindow);
        CombinedCacheSnapshot restoredWindow = combineStack.snapshot();
        boolean completeFile = restoredWindow.offset == 0L
                && restoredWindow.endOffset() >= cache.fileSize;
        if (combineStack.segmentCount() < 2 && !completeFile) {
            return null;
        }
        boolean coversOffset = ReaderPosition.cacheCoversOffset(cache.fileSize,
                restoredWindow.offset, restoredWindow.bytesRead, requestedOffset);
        if (!coversOffset) return null;
        long clampedTarget = cache.fileSize <= 0L ? 0L
                : Math.max(0L, Math.min(requestedOffset, cache.fileSize - 1L));
        return new CacheWindowLoad(
                cache.fileSize, clampedTarget, combineStack, restoredWindow);
    }

    private void requestReaderPageWindow(Book book, CombinedCacheSnapshot cache,
                                         long anchorOffset) {
        if (book == null || cache == null || readerText == null || readerScroll == null) return;
        readerScroll.post(() -> {
            if (currentBook != book || currentCache != cache) return;
            ReaderPagePaginator.LayoutSpec spec = currentPageLayoutSpec();
            if (spec == null) {
                readerScroll.post(() -> requestReaderPageWindow(
                        book, cache, anchorOffset));
                return;
            }
            long requestId = readerTasks.nextPage();
            loadingReaderPages = true;
            resettingReaderPages = true;
            loadingChunk = true;
            suppressProgressSave = true;
            readerTasks.pages.execute(() -> {
                List<ReaderPage> pages = readerPagePaginator.paginateAround(
                        cache, anchorOffset, spec, PAGE_WINDOW_PREFETCH_EACH_SIDE);
                mainHandler.post(() -> finishReaderPageWindow(
                        book, cache, spec.key, anchorOffset, requestId, pages));
            });
        });
    }

    private ReaderPagePaginator.LayoutSpec currentPageLayoutSpec() {
        if (readerText == null || readerScroll == null) return null;
        int width = readerText.getWidth()
                - readerText.getPaddingLeft() - readerText.getPaddingRight();
        int height = fittedReaderVisibleHeight
                - readerText.getPaddingTop() - readerText.getPaddingBottom();
        if (width <= 0 || height <= 0) return null;
        TextPaint paint = new TextPaint(readerText.getPaint());
        String highlightQuery = temporarySearchReading && searchSession != null
                && searchSession.book == currentBook ? searchSession.query : null;
        int highlightColor = isDarkTheme(appTheme())
                ? Color.rgb(126, 92, 0) : Color.rgb(255, 224, 130);
        return new ReaderPagePaginator.LayoutSpec(
                paint, pageLayoutGeneration, width, height,
                readerText.getLineSpacingExtra(), readerText.getLineSpacingMultiplier(),
                readerText.getBreakStrategy(), readerText.getHyphenationFrequency(),
                highlightQuery, highlightColor);
    }

    private void finishReaderPageWindow(Book book, CombinedCacheSnapshot sourceCache,
                                        long layoutKey, long anchorOffset, long requestId,
                                        List<ReaderPage> pages) {
        if (requestId != readerTasks.pageGeneration() || currentBook != book) return;
        loadingReaderPages = false;
        resettingReaderPages = false;
        if (currentCache != sourceCache || pageLayoutGeneration != layoutKey) {
            requestReaderPageWindow(book, currentCache, book.offset);
            return;
        }
        if (pages == null || pages.isEmpty()) {
            loadingChunk = false;
            suppressProgressSave = false;
            return;
        }
        if (!readerPageWindow.reset(pages, anchorOffset, book.fileSize)) {
            loadingChunk = false;
            suppressProgressSave = false;
            Toast.makeText(this, "分页结果未覆盖目标位置", Toast.LENGTH_LONG).show();
            return;
        }
        ReaderPage currentPage = readerPageWindow.current();
        if (currentPage == null) {
            loadingChunk = false;
            suppressProgressSave = false;
            return;
        }
        showCurrentReaderPage();
        loadingChunk = false;
        suppressProgressSave = false;
        readerText.post(this::cacheCurrentPageSnapshot);
        maybeRefillCombineStack();
        maybeRefillReaderPageWindow();
    }

    private ReaderCache readReaderCache(Book book) { return readerCacheStore.read(book); }

    private void saveReaderCache(Book book, CacheWindowLoad load) {
        if (book == null || load == null || load.cache == null) return;
        final File source = new File(book.path);
        pendingReaderCache = new ReaderCacheWrite(book, load.fileSize, source.lastModified(),
                load.cache.offset, load.cache.bytesRead, load.cache.text);
        mainHandler.removeCallbacks(readerCacheWriteRunnable);
        mainHandler.postDelayed(readerCacheWriteRunnable, READER_CACHE_WRITE_DELAY_MS);
    }

    private void flushReaderCacheWrite() {
        mainHandler.removeCallbacks(readerCacheWriteRunnable);
        ReaderCacheWrite cache = pendingReaderCache;
        pendingReaderCache = null;
        if (cache != null) writeReaderCache(cache);
    }

    private void cancelReaderCacheWrite(Book book) {
        if (pendingReaderCache != null && pendingReaderCache.book == book) {
            pendingReaderCache = null;
            mainHandler.removeCallbacks(readerCacheWriteRunnable);
        }
    }

    private void writeReaderCache(ReaderCacheWrite cache) {
        readerTasks.cache.execute(() -> readerCacheStore.write(cache));
    }

    private boolean hasBookIndex(Book book, long fileSize) {
        synchronized (book) {
            return book.indexOffsets != null && book.indexFileSize == fileSize;
        }
    }

    private void requestBookIndex(Book book, long sourceFileSize) {
        synchronized (book) {
            if (book.indexBuilding
                    || (book.indexOffsets != null && book.indexFileSize == sourceFileSize)) {
                return;
            }
            book.indexBuilding = true;
        }
        readerTasks.index.execute(() -> {
            try {
                ensureBookIndex(book, new File(book.path));
            } catch (Exception ignored) {
            } finally {
                synchronized (book) {
                    book.indexBuilding = false;
                }
            }
        });
    }

    private void maybeRefillCombineStack() {
        if (suppressProgressSave || loadingChunk || currentBook == null
                || currentCombineStack == null || currentCache == null) return;
        long anchorOffset = currentBook.offset;
        if (currentCombineStack.needsBackwardRefill(anchorOffset)) {
            prefetchBackwardSegment(currentBook, currentCombineStack);
        }
        if (currentCombineStack.needsForwardRefill(anchorOffset, currentBook.fileSize)) {
            prefetchForwardSegment(currentBook, currentCombineStack);
        }
    }

    private void prefetchBackwardSegment(Book book, CacheCombineStack combineStack) {
        if (loadingBackwardSegment || combineStack.startOffset() <= 0L) return;
        loadingBackwardSegment = true;
        long generation = cacheStackGeneration;
        long requestId = readerTasks.loadGeneration();
        long segmentEnd = combineStack.startOffset();
        readerTasks.io.execute(() -> {
            CacheSegment segment = null;
            CacheCombineStack preparedStack = null;
            CombinedCacheSnapshot preparedCache = null;
            try {
                File file = new File(book.path);
                long desiredStart = Math.max(0L, segmentEnd - CACHE_SEGMENT_BYTES);
                long segmentStart = hasBookIndex(book, file.length())
                        ? indexedReadableOffset(book, file, desiredStart)
                        : findReadableOffset(file, desiredStart, book.encoding);
                int bytes = (int) Math.min(Integer.MAX_VALUE,
                        Math.max(0L, segmentEnd - segmentStart));
                if (bytes > 0) {
                    segment = readCachedSegment(file, segmentStart, bytes, book.encoding);
                }
                if (segment != null && segment.bytesRead > 0) {
                    preparedStack = combineStack.copy();
                    preparedStack.appendBackward(segment);
                    preparedCache = preparedStack.snapshot();
                }
            } catch (Exception ignored) {
            }
            CacheSegment loaded = segment;
            CacheCombineStack readyStack = preparedStack;
            CombinedCacheSnapshot readyCache = preparedCache;
            mainHandler.post(() -> finishBackwardPrefetch(
                    book, combineStack, generation, requestId,
                    loaded, readyStack, readyCache));
        });
    }

    private void finishBackwardPrefetch(Book book, CacheCombineStack combineStack,
                                        long generation, long requestId,
                                        CacheSegment loaded,
                                        CacheCombineStack preparedStack,
                                        CombinedCacheSnapshot preparedCache) {
        if (generation != cacheStackGeneration || requestId != readerTasks.loadGeneration()
                || currentBook != book || currentCombineStack != combineStack) {
            return;
        }
        loadingBackwardSegment = false;
        if (loaded == null || loaded.bytesRead <= 0
                || preparedStack == null || preparedCache == null
                || loaded.endOffset() != combineStack.startOffset()
                || !combineStack.needsBackwardRefill(book.offset)) {
            return;
        }
        publishPreparedCombinedStack(combineStack, preparedStack, preparedCache);
    }

    private void prefetchForwardSegment(Book book, CacheCombineStack combineStack) {
        if (loadingForwardSegment || combineStack.endOffset() >= book.fileSize) return;
        loadingForwardSegment = true;
        long generation = cacheStackGeneration;
        long requestId = readerTasks.loadGeneration();
        long segmentStart = combineStack.endOffset();
        readerTasks.io.execute(() -> {
            CacheSegment segment = null;
            CacheCombineStack preparedStack = null;
            CombinedCacheSnapshot preparedCache = null;
            try {
                segment = readCachedSegment(new File(book.path), segmentStart,
                        CACHE_SEGMENT_BYTES, book.encoding);
                if (segment != null && segment.bytesRead > 0) {
                    preparedStack = combineStack.copy();
                    preparedStack.appendForward(segment);
                    preparedCache = preparedStack.snapshot();
                }
            } catch (Exception ignored) {
            }
            CacheSegment loaded = segment;
            CacheCombineStack readyStack = preparedStack;
            CombinedCacheSnapshot readyCache = preparedCache;
            mainHandler.post(() -> finishForwardPrefetch(
                    book, combineStack, generation, requestId,
                    loaded, readyStack, readyCache));
        });
    }

    private void finishForwardPrefetch(Book book, CacheCombineStack combineStack,
                                       long generation, long requestId,
                                       CacheSegment loaded,
                                       CacheCombineStack preparedStack,
                                       CombinedCacheSnapshot preparedCache) {
        if (generation != cacheStackGeneration || requestId != readerTasks.loadGeneration()
                || currentBook != book || currentCombineStack != combineStack) {
            return;
        }
        loadingForwardSegment = false;
        if (loaded == null || loaded.bytesRead <= 0
                || preparedStack == null || preparedCache == null
                || loaded.offset != combineStack.endOffset()
                || !combineStack.needsForwardRefill(book.offset, book.fileSize)) {
            return;
        }
        publishPreparedCombinedStack(combineStack, preparedStack, preparedCache);
    }

    private void publishPreparedCombinedStack(CacheCombineStack previousStack,
                                              CacheCombineStack preparedStack,
                                              CombinedCacheSnapshot preparedCache) {
        if (currentCombineStack != previousStack || preparedCache.bytesRead <= 0) return;
        cacheStackGeneration++;
        loadingBackwardSegment = false;
        loadingForwardSegment = false;
        currentCombineStack = preparedStack;
        currentCache = preparedCache;
        boolean restartReset = loadingReaderPages && resettingReaderPages;
        if (loadingReaderPages) {
            readerTasks.nextPage();
            loadingReaderPages = false;
            resettingReaderPages = false;
        }
        if (!temporarySearchReading && currentBook != null) {
            saveReaderCache(currentBook, new CacheWindowLoad(currentBook.fileSize,
                    currentBook.offset, preparedStack, preparedCache));
        }
        if (restartReset && currentBook != null) {
            ReaderPage page = readerPageWindow.current();
            long anchorOffset = page == null ? currentBook.offset : page.startOffset;
            requestReaderPageWindow(currentBook, preparedCache, anchorOffset);
        } else {
            maybeRefillReaderPageWindow();
        }
    }

    private void pageBackward() {
        if (currentBook != null && syncCoordinator.isPreparing(currentBook.id)) return;
        if (!autoPageDispatching) scheduleAutoPage();
        if (pageAnimating || loadingChunk || suppressProgressSave) return;
        if (readerPageWindow.pagesBefore() <= 0) {
            maybeRefillReaderPageWindow();
            return;
        }
        animatePageTurn(-1, this::performPageBackward);
    }

    private void pageForward() {
        if (currentBook != null && syncCoordinator.isPreparing(currentBook.id)) return;
        if (!autoPageDispatching) scheduleAutoPage();
        if (pageAnimating || loadingChunk || suppressProgressSave) return;
        if (readerPageWindow.pagesAfter() <= 0) {
            maybeRefillReaderPageWindow();
            return;
        }
        animatePageTurn(1, this::performPageForward);
    }

    private void performPageBackward() {
        if (currentBook == null || !readerPageWindow.moveBackward()) return;
        if (!temporarySearchReading) applyFormalProgress(currentBook, readerPageWindow.current().startOffset, null);
        preferredPageRefillDirection = PAGE_DIRECTION_BACKWARD;
        showCurrentReaderPage();
        maybeRefillCombineStack();
        maybeRefillReaderPageWindow();
    }

    private void performPageForward() {
        if (currentBook == null || !readerPageWindow.moveForward()) return;
        if (!temporarySearchReading) applyFormalProgress(currentBook, readerPageWindow.current().startOffset, null);
        preferredPageRefillDirection = PAGE_DIRECTION_FORWARD;
        showCurrentReaderPage();
        maybeRefillCombineStack();
        maybeRefillReaderPageWindow();
    }

    private void showCurrentReaderPage() {
        ReaderPage page = readerPageWindow.current();
        if (page == null || currentBook == null || readerText == null || readerScroll == null) return;
        pageStateGeneration++;
        releasePageSnapshot();
        readerText.setReaderPage(page, readerDisplayText(page.text, currentBook));
        readerScroll.scrollTo(0, 0);
        if (temporarySearchReading) {
            currentBook.offset = Math.min(page.startOffset, currentBook.fileSize);
            currentBook.progress = currentBook.fileSize <= 0
                    ? 0f : currentBook.offset / (float) currentBook.fileSize;
        }
        if (!temporarySearchReading) syncCoordinator.onPageReady(currentBook.id);
        scheduleBooksSave();
        updateProgressText();
        if (seekBar != null && !seekTracking) {
            seekBar.setProgress((int) (currentBook.progress * 1000f));
        }
        showPageIndicator(page.startOffset);
    }

    private void showPageIndicator(long offset) {
        if (!SHOW_PAGE_OFFSET_INDICATOR || pageIndicator == null) return;
        mainHandler.removeCallbacks(hidePageIndicatorRunnable);
        pageIndicator.setText("Offset " + String.format(Locale.getDefault(), "%,d", offset));
        pageIndicator.animate().alpha(0.70f).setDuration(100L).start();
        mainHandler.postDelayed(hidePageIndicatorRunnable, 1_000L);
    }

    private void maybeRefillReaderPageWindow() {
        if (loadingReaderPages || loadingChunk || currentBook == null
                || currentCache == null || readerPageWindow.isEmpty()) return;
        ReaderPageRefillPolicy.Decision decision = ReaderPageRefillPolicy.choose(
                readerPageWindow.pagesBefore(), readerPageWindow.pagesAfter(),
                readerPageWindow.firstStartOffset() > currentCache.offset,
                readerPageWindow.lastEndOffset() < currentCache.endOffset(),
                preferredPageRefillDirection);
        if (decision != null) requestReaderPages(decision.direction, decision.pageCount);
    }

    private void requestReaderPages(int direction, int requestedPages) {
        if (currentBook == null || currentCache == null || readerText == null
                || readerScroll == null || loadingReaderPages) return;
        ReaderPagePaginator.LayoutSpec spec = currentPageLayoutSpec();
        if (spec == null) {
            readerScroll.post(() -> requestReaderPages(direction, requestedPages));
            return;
        }
        Book book = currentBook;
        CombinedCacheSnapshot cache = currentCache;
        long boundaryOffset = direction == PAGE_DIRECTION_FORWARD
                ? readerPageWindow.lastEndOffset() : readerPageWindow.firstStartOffset();
        long requestId = readerTasks.nextPage();
        loadingReaderPages = true;
        resettingReaderPages = false;
        int batchSize = Math.max(1, requestedPages);
        readerTasks.pages.execute(() -> {
            List<ReaderPage> pages = direction == PAGE_DIRECTION_FORWARD
                    ? readerPagePaginator.paginateForward(
                            cache, boundaryOffset, spec, batchSize)
                    : readerPagePaginator.paginateBackward(
                            cache, boundaryOffset, spec, batchSize);
            mainHandler.post(() -> finishReaderPageBatch(
                    book, cache, spec.key, requestId, direction, boundaryOffset, pages));
        });
    }

    private void finishReaderPageBatch(Book book, CombinedCacheSnapshot sourceCache,
                                       long layoutKey, long requestId, int direction,
                                       long expectedBoundary, List<ReaderPage> pages) {
        if (requestId != readerTasks.pageGeneration() || currentBook != book) return;
        loadingReaderPages = false;
        resettingReaderPages = false;
        boolean sourceIsCurrent = currentCache == sourceCache
                && pageLayoutGeneration == layoutKey;
        boolean appended = false;
        if (sourceIsCurrent && pages != null && !pages.isEmpty()) {
            ReaderPage currentPage = readerPageWindow.current();
            long anchorOffset = currentPage == null ? book.offset : currentPage.startOffset;
            appended = direction == PAGE_DIRECTION_FORWARD
                    ? readerPageWindow.appendForwardPages(
                            pages, expectedBoundary, anchorOffset, book.fileSize)
                    : readerPageWindow.prependBackwardPages(
                            pages, expectedBoundary, anchorOffset, book.fileSize);
        }
        if (!sourceIsCurrent) {
            maybeRefillReaderPageWindow();
            return;
        }
        if (!appended && pages != null && !pages.isEmpty()) {
            rebuildReaderPageWindow();
            return;
        }
        if (preferredPageRefillDirection == PAGE_DIRECTION_NONE) {
            preferredPageRefillDirection = direction;
        }
        maybeRefillCombineStack();
        maybeRefillReaderPageWindow();
    }

    private void animatePageTurn(int direction, Runnable turnAction) {
        if (readerText == null || readerScroll == null || readerFrame == null
                || readerScroll.getWidth() <= 0 || readerScroll.getHeight() <= 0) {
            turnAction.run();
            return;
        }
        pageAnimating = true;
        Bitmap pageBitmap;
        if (isCurrentPageSnapshotValid()) {
            pageBitmap = currentPageSnapshot;
            currentPageSnapshot = null;
            clearSnapshotMetadata();
        } else {
            releasePageSnapshot();
            pageBitmap = captureCurrentPage();
        }
        if (pageBitmap == null) {
            pageAnimating = false;
            turnAction.run();
            return;
        }
        final Bitmap animationBitmap = pageBitmap;

        ImageView turningPage = createPageOverlay(animationBitmap, direction);
        readerFrame.addView(turningPage, pageOverlayLayoutParams());

        // The validated page 0 stays on top; the destination (+1/-1) is placed underneath.
        turnAction.run();
        turningPage.animate()
                .rotationY(direction > 0 ? -90f : 90f)
                .setInterpolator(new AccelerateDecelerateInterpolator())
                .setDuration(300)
                .withEndAction(() -> {
                    removePageOverlay(turningPage, animationBitmap);
                    pageAnimating = false;
                    readerScroll.post(() -> {
                        cacheCurrentPageSnapshot();
                        maybeRefillCombineStack();
                        maybeRefillReaderPageWindow();
                    });
                })
                .start();
    }

    private ImageView createPageOverlay(Bitmap bitmap, int direction) {
        ImageView page = new ImageView(this);
        page.setImageBitmap(bitmap);
        page.setScaleType(ImageView.ScaleType.FIT_XY);
        page.setCameraDistance(getResources().getDisplayMetrics().density * 12000f);
        page.setPivotX(direction >= 0 ? 0f : readerScroll.getWidth());
        page.setPivotY(readerScroll.getHeight() / 2f);
        page.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        return page;
    }

    private FrameLayout.LayoutParams pageOverlayLayoutParams() {
        FrameLayout.LayoutParams pageLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                readerScroll.getHeight(),
                Gravity.TOP);
        pageLp.topMargin = readerRoot.getTop() + readerScroll.getTop();
        return pageLp;
    }

    private void removePageOverlay(ImageView page, Bitmap bitmap) {
        ViewGroup parent = page.getParent() instanceof ViewGroup
                ? (ViewGroup) page.getParent() : null;
        if (parent != null) parent.removeView(page);
        page.setImageDrawable(null);
        if (!bitmap.isRecycled()) bitmap.recycle();
    }

    private Bitmap captureCurrentPage() {
        if (readerScroll == null || readerScroll.getWidth() <= 0
                || readerScroll.getHeight() <= 0) {
            return null;
        }
        try {
            Bitmap bitmap = Bitmap.createBitmap(
                    readerScroll.getWidth(),
                    readerScroll.getHeight(),
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            int pageColor = currentBook == null
                    ? Color.WHITE
                    : backgroundColor(appTheme());
            canvas.drawColor(pageColor);
            canvas.save();
            canvas.clipRect(0, 0, readerScroll.getWidth(), readerScroll.getHeight());
            canvas.translate(0f, -readerScroll.getScrollY());
            readerText.draw(canvas);
            canvas.restore();
            return bitmap;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void cacheCurrentPageSnapshot() {
        if (pageAnimating || currentBook == null || !currentBook.pageMode) return;
        Bitmap snapshot = captureCurrentPage();
        if (snapshot == null) return;
        releasePageSnapshot();
        currentPageSnapshot = snapshot;
        ReaderPage page = readerPageWindow.current();
        snapshotPageOffset = page == null ? -1L : page.startOffset;
        snapshotScrollY = readerScroll.getScrollY();
        snapshotWidth = readerScroll.getWidth();
        snapshotHeight = readerScroll.getHeight();
        snapshotFontSize = readingFontSize();
        snapshotTheme = appTheme();
        snapshotGeneration = pageStateGeneration;
    }

    private boolean isCurrentPageSnapshotValid() {
        return currentPageSnapshot != null
                && !currentPageSnapshot.isRecycled()
                && currentBook != null
                && readerScroll != null
                && readerPageWindow.current() != null
                && snapshotPageOffset == readerPageWindow.current().startOffset
                && snapshotScrollY == readerScroll.getScrollY()
                && snapshotWidth == readerScroll.getWidth()
                && snapshotHeight == readerScroll.getHeight()
                && Float.compare(snapshotFontSize, readingFontSize()) == 0
                && snapshotTheme == appTheme()
                && snapshotGeneration == pageStateGeneration;
    }

    private void releasePageSnapshot() {
        if (currentPageSnapshot != null && !currentPageSnapshot.isRecycled()) {
            currentPageSnapshot.recycle();
        }
        currentPageSnapshot = null;
        clearSnapshotMetadata();
    }

    private void clearSnapshotMetadata() {
        snapshotPageOffset = -1L;
        snapshotScrollY = -1;
        snapshotWidth = -1;
        snapshotHeight = -1;
        snapshotFontSize = -1f;
        snapshotTheme = -1;
        snapshotGeneration = -1L;
    }

    private CacheSegment readSegment(File file, long offset, int maxBytes,
                                     String encoding) throws Exception {
        return ReaderSegmentSource.read(file, offset, maxBytes, charsetFor(encoding));
    }

    private Charset charsetFor(String encoding) {
        return Charset.forName(encoding == null ? "UTF-8" : encoding);
    }

    private CacheSegment readCachedSegment(File file, long offset, int maxBytes,
                                           String encoding) throws Exception {
        long safeOffset = Math.max(0L, Math.min(offset, Math.max(0L, file.length() - 1L)));
        String key = file.getAbsolutePath() + ":" + file.length() + ":"
                + file.lastModified() + ":" + encoding
                + ":" + safeOffset + ":" + maxBytes;
        synchronized (segmentCache) {
            CacheSegment cached = segmentCache.get(key);
            if (cached != null) return cached;
        }
        CacheSegment chunk = readSegment(file, safeOffset, maxBytes, encoding);
        synchronized (segmentCache) {
            segmentCache.put(key, chunk);
        }
        return chunk;
    }

    private void ensureBookIndex(Book book, File file) throws Exception {
        long size = file.length();
        synchronized (book) {
            if (book.indexOffsets != null && book.indexFileSize == size) return;
        }
        ArrayList<Long> offsets = new ArrayList<>(ReaderSegmentSource.buildReadableIndex(
                file, book.encoding, INDEX_STEP_BYTES));
        synchronized (book) {
            book.indexOffsets = offsets;
            book.indexFileSize = size;
        }
    }

    private long indexedReadableOffset(Book book, File file, long targetOffset) throws Exception {
        List<Long> offsets;
        long size = file.length();
        synchronized (book) {
            offsets = book.indexOffsets;
        }
        if (offsets != null && !offsets.isEmpty()) {
            long target = Math.max(0L, Math.min(targetOffset, Math.max(0L, size - 1L)));
            int low = 0;
            int high = offsets.size() - 1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                long value = offsets.get(mid);
                if (value <= target) {
                    low = mid + 1;
                } else {
                    high = mid - 1;
                }
            }
            long indexed = offsets.get(Math.max(0, high));
            if (target - indexed <= INDEX_STEP_BYTES + 4096L) {
                return indexed;
            }
        }
        return findReadableOffset(file, targetOffset, book.encoding);
    }

    private long findReadableOffset(File file, long targetOffset, String encoding) throws Exception {
        return ReaderSegmentSource.findReadableOffset(file, targetOffset, encoding);
    }

    private void toggleSeekPanel() {
        if (seekPanel != null) {
            seekPanel.setVisibility(seekPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            alignMenusToReaderViewport();
        }
    }

    private void collapseSeekPanel() {
        if (seekPanel != null) seekPanel.setVisibility(View.GONE);
    }

    private void configureRepeatingProgressStep(View button, float delta) {
        final boolean[] repeated = {false};
        final Runnable[] repeat = new Runnable[1];
        repeat[0] = () -> {
            repeated[0] = true;
            adjustProgressByPercent(delta);
            mainHandler.postDelayed(repeat[0], 120L);
        };
        button.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    repeated[0] = false;
                    mainHandler.postDelayed(repeat[0], 420L);
                    view.setPressed(true);
                    return true;
                case MotionEvent.ACTION_UP:
                    mainHandler.removeCallbacks(repeat[0]);
                    view.setPressed(false);
                    if (!repeated[0]) adjustProgressByPercent(delta);
                    view.performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    mainHandler.removeCallbacks(repeat[0]);
                    view.setPressed(false);
                    return true;
                default:
                    return true;
            }
        });
    }

    private void showReaderMenus() {
        saveCurrentProgress();
        collapseSeekPanel();
        readerMenusOpen = true;
        alignMenusToReaderViewport();
        animateMenuIn(readerTopBar, -dp(72));
        animateMenuIn(readerBottomBar, dp(120));
    }

    private void showReaderMenusImmediately() {
        collapseSeekPanel();
        readerMenusOpen = true;
        alignMenusToReaderViewport();
        showMenuImmediately(readerTopBar);
        showMenuImmediately(readerBottomBar);
    }

    private void showMenuImmediately(View menu) {
        if (menu == null) return;
        menu.animate().cancel();
        menu.setTranslationY(0f);
        menu.setAlpha(1f);
        menu.setVisibility(View.VISIBLE);
    }

    private void hideReaderMenus() {
        saveCurrentProgress();
        collapseSeekPanel();
        readerMenusOpen = false;
        animateMenuOut(readerTopBar, -dp(72));
        animateMenuOut(readerBottomBar, dp(120));
    }

    private void animateMenuIn(View menu, float startTranslationY) {
        if (menu == null) return;
        menu.animate().cancel();
        menu.setVisibility(View.VISIBLE);
        menu.setAlpha(0f);
        menu.setTranslationY(startTranslationY);
        menu.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(240)
                .start();
    }

    private void animateMenuOut(View menu, float endTranslationY) {
        if (menu == null || menu.getVisibility() != View.VISIBLE) return;
        menu.animate().cancel();
        menu.animate()
                .translationY(endTranslationY)
                .alpha(0f)
                .setDuration(220)
                .withEndAction(() -> {
                    if (!readerMenusOpen) {
                        menu.setVisibility(View.GONE);
                        menu.setTranslationY(0f);
                        menu.setAlpha(1f);
                        if (menu == readerBottomBar && seekPanel != null) {
                            seekPanel.setVisibility(View.GONE);
                        }
                    }
                })
                .start();
    }

    private boolean areReaderMenusVisible() {
        return readerMenusOpen;
    }

    private void adjustProgressByPercent(float percentDelta) {
        if (currentBook == null) return;
        saveCurrentProgress();
        float next = Math.max(0f, Math.min(1f, currentBook.progress + percentDelta / 100f));
        pendingSeekProgress = next;
        currentBook.progress = next;
        updateProgressText(next);
        if (seekBar != null) seekBar.setProgress(Math.round(next * 1000f));
        loadCacheWindowAtProgress(next);
    }

    private void updateFontSize(float delta) {
        if (currentBook == null || readerText == null) return;
        saveCurrentProgress();
        float fontSize = ReaderSettingsOptions.normalizeFontSize(readingFontSize() + delta);
        setReadingFontSize(fontSize);
        pageLayoutGeneration++;
        pageStateGeneration++;
        readerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize);
        refreshReaderSpacing(true);
        readerScroll.post(() -> readerScroll.postOnAnimation(this::rebuildReaderPageWindow));
    }

    private void rebuildReaderPageWindow() {
        if (currentBook == null || currentCache == null) return;
        ReaderPage page = readerPageWindow.current();
        long anchorOffset = page == null ? currentBook.offset : page.startOffset;
        readerTasks.nextPage();
        loadingReaderPages = false;
        resettingReaderPages = false;
        requestReaderPageWindow(currentBook, currentCache, anchorOffset);
    }

    private void refreshReaderSpacing() {
        refreshReaderSpacing(true);
    }

    private void refreshReaderSpacing(boolean updateViewportBounds) {
        if (currentBook == null) return;
        float fontSize = readingFontSize();
        boolean needsViewportFit = updateViewportBounds
                || fittedReaderBottomInset < 0
                || Float.compare(fittedReaderFontSize, fontSize) != 0;
        if (needsViewportFit) {
            applyReaderSafePadding();
        }
        applyReaderLineSpacing(fontSize);
        if (readerText != null) {
            readerText.post(() -> fitReaderViewportToWholeLines(fontSize));
        } else if (readerScroll != null) {
            readerScroll.post(this::cacheCurrentPageSnapshot);
        }
    }

    private void applyReaderLineSpacing(float fontSize) {
        if (readerText == null) return;
        int extra = (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                ReaderDisplayPolicy.lineSpacingExtraSp(
                        fontSize, readingLineSpacingRatio()),
                getResources().getDisplayMetrics());
        readerText.setLineSpacing(extra, 1.0f);
    }

    private android.graphics.Typeface readerTypeface(int family) {
        int style = ReaderDisplayPolicy.fontUsesItalicStyle(family)
                ? android.graphics.Typeface.ITALIC : android.graphics.Typeface.NORMAL;
        return android.graphics.Typeface.create(
                ReaderDisplayPolicy.fontFamilyName(family), style);
    }

    private void applyKeepScreenOn(boolean enabled) {
        if (enabled) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void applyReaderSafePadding() {
        if (readerRoot == null || readerScroll == null) return;
        int topInset = readerTopInset();
        int bottomInset = readerBottomInset();
        if (readerRoot.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) readerRoot.getLayoutParams();
            lp.topMargin = topInset;
            lp.bottomMargin = bottomInset;
            readerRoot.setLayoutParams(lp);
        }
        readerRoot.setPadding(0, 0, 0, 0);
        readerScroll.setPadding(0, 0, 0, 0);
        resetReaderContentFrameHeight();
        alignMenusToReaderViewport();
    }

    private void resetReaderContentFrameHeight() {
        if (readerScroll == null || !(readerScroll.getLayoutParams() instanceof LinearLayout.LayoutParams)) {
            return;
        }
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) readerScroll.getLayoutParams();
        lp.height = 0;
        lp.weight = 1f;
        readerScroll.setLayoutParams(lp);
        fittedReaderVisibleHeight = -1;
        readerContainerHeight = -1;
    }

    private int readerTopInset() {
        return statusBarHeight() + dp(7);
    }

    private int readerBottomInset() {
        WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
        if (insets == null) return dp(24) + dp(18);
        // A search result can open while the keyboard is still animating away.
        // Only reserve the permanent window inset in the reader's fixed margins.
        int bottom = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()
                        | WindowInsets.Type.displayCutout()).bottom
                : insets.getStableInsetBottom();
        return bottom + dp(18);
    }

    private void fitReaderViewportToWholeLines(float fontSize) {
        if (readerRoot == null || readerScroll == null || readerText == null) {
            return;
        }
        // readerRoot is the fixed reader container. Its measured height already
        // excludes the status and navigation areas on the current device.
        int available = Math.max(0, readerRoot.getHeight());
        if (available <= 0) return;

        Layout layout = readerText.getLayout();
        int lineHeight;
        if (layout != null && layout.getLineCount() > 0) {
            lineHeight = layout.getLineBottom(0) - layout.getLineTop(0);
        } else {
            android.graphics.Paint.FontMetricsInt metrics = readerText.getPaint().getFontMetricsInt();
            lineHeight = metrics.descent - metrics.ascent
                    + Math.max(0, Math.round(readerText.getLineSpacingExtra()));
        }
        lineHeight = Math.max(1, lineHeight);
        int fullLines = Math.max(1, available / lineHeight);
        int fittedVisible = Math.max(1, Math.min(available, fullLines * lineHeight));
        boolean heightChanged = applyReaderContentFrameHeight(fittedVisible);
        if (fittedReaderVisibleHeight != fittedVisible || heightChanged) {
            pageStateGeneration++;
            pageLayoutGeneration++;
            fittedReaderBottomInset = readerBottomInset();
            fittedReaderFontSize = fontSize;
            fittedReaderVisibleHeight = fittedVisible;
            readerRoot.post(() -> {
                alignMenusToReaderViewport();
                if (!readerPageWindow.isEmpty() && !loadingChunk) {
                    readerScroll.post(this::rebuildReaderPageWindow);
                } else {
                    readerScroll.post(this::cacheCurrentPageSnapshot);
                }
            });
        } else {
            fittedReaderBottomInset = readerBottomInset();
            fittedReaderFontSize = fontSize;
            fittedReaderVisibleHeight = fittedVisible;
            readerScroll.post(this::cacheCurrentPageSnapshot);
        }
    }

    private boolean applyReaderContentFrameHeight(int height) {
        if (readerScroll == null || !(readerScroll.getLayoutParams() instanceof LinearLayout.LayoutParams)) {
            return false;
        }
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) readerScroll.getLayoutParams();
        if (lp.height == height && lp.weight == 0f) return false;
        lp.height = height;
        lp.weight = 0f;
        readerScroll.setLayoutParams(lp);
        return true;
    }

    private void alignMenusToReaderViewport() {
        if (readerFrame == null || readerRoot == null || readerScroll == null
                || readerFrame.getHeight() <= 0) {
            return;
        }
        int viewportTop = readerRoot.getTop();
        int viewportBottom = readerRoot.getBottom();
        if (readerTopBar != null
                && readerTopBar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) readerTopBar.getLayoutParams();
            lp.topMargin = viewportTop;
            readerTopBar.setLayoutParams(lp);
        }
        if (readerBottomBar != null
                && readerBottomBar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) readerBottomBar.getLayoutParams();
            lp.bottomMargin = Math.max(0, readerFrame.getHeight() - viewportBottom);
            readerBottomBar.setLayoutParams(lp);
        }
    }

    private int statusBarHeight() {
        WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
        return insets == null ? dp(24) : insets.getSystemWindowInsetTop();
    }

    private int navigationBarHeight() {
        WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
        return insets == null ? dp(24) : insets.getSystemWindowInsetBottom();
    }

    private int readerBottomOverlayHeight() {
        if (readerBottomBar == null || readerBottomBar.getVisibility() != View.VISIBLE) return 0;
        int height = readerBottomBar.getHeight();
        if (height > 0) return height;
        int seekHeight = seekPanel != null && seekPanel.getVisibility() == View.VISIBLE ? dp(96) : 0;
        return seekHeight + dp(56) + dp(20);
    }

    private void saveCurrentProgress() {
        if (suppressProgressSave || currentBook == null) return;
        ReaderPage page = readerPageWindow.current();
        if (page == null) return;
        saveBooks();
        if (seekBar != null) seekBar.setProgress((int) (currentBook.progress * 1000f));
    }

    private boolean applyFormalProgress(Book book, long offset, Long preservedReadAtMs) {
        return syncCoordinator.recordProgress(book, offset, preservedReadAtMs);
    }

    private void updateProgressText() {
        if (progressButton != null && currentBook != null) {
            progressButton.setText(syncCoordinator != null && syncCoordinator.isPreparing(currentBook.id)
                    ? "正在比较进度…" : String.format(Locale.getDefault(), "%.2f%%", currentBook.progress * 100f));
        }
    }

    private void updateProgressText(float progress) {
        if (progressButton != null) {
            float value = Math.max(0f, Math.min(1f, progress));
            progressButton.setText(String.format(Locale.getDefault(), "%.2f%%", value * 100f));
        }
    }

    private Button makeButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        UiKit.styleButton(this,button,Color.TRANSPARENT,textColor(appTheme()),UiKit.CONTROL_RADIUS);
        return button;
    }

    private void refreshAutoPageButton() {
        Book book = currentBook;
        if (autoPageButton == null || book == null) return;
        boolean dark = isDarkTheme(appTheme());
        boolean enabled = AutoPageOptions.normalize(autoPageSeconds) != AutoPageOptions.OFF;
        int foreground = enabled
                ? (dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT)
                : (dark ? UiKit.DARK_TEXT : UiKit.LIGHT_TEXT);
        int background = enabled
                ? (dark ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER)
                : (dark ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT);
        autoPageButton.setImageResource(enabled
                ? R.drawable.ic_auto_page_stop
                : R.drawable.ic_auto_page);
        UiKit.styleIconButton(this, autoPageButton, foreground, background, 14);
        autoPageButton.setContentDescription(autoPageDescription(autoPageSeconds));
    }

    private void refreshKeepScreenOnButton() {
        if (keepScreenOnButton == null) return;
        boolean dark = isDarkTheme(appTheme());
        boolean enabled = readingKeepScreenOn();
        int foreground = enabled
                ? (dark ? UiKit.DARK_ACCENT : UiKit.LIGHT_ACCENT)
                : (dark ? UiKit.DARK_TEXT : UiKit.LIGHT_TEXT);
        int background = enabled
                ? (dark ? UiKit.DARK_ACCENT_CONTAINER : UiKit.LIGHT_ACCENT_CONTAINER)
                : (dark ? UiKit.DARK_SURFACE_VARIANT : UiKit.LIGHT_SURFACE_VARIANT);
        UiKit.styleIconButton(this, keepScreenOnButton, foreground, background, 14);
        keepScreenOnButton.setSelected(enabled);
        keepScreenOnButton.setContentDescription(
                enabled ? "阅读时锁屏已开启" : "阅读时锁屏已关闭");
    }

    private String autoPageDescription(int seconds) {
        int normalized = AutoPageOptions.normalize(seconds);
        return normalized == AutoPageOptions.OFF
                ? "自动翻页已关闭"
                : "自动翻页，每 " + normalized + " 秒";
    }

    private void scheduleAutoPage() {
        mainHandler.removeCallbacks(autoPageRunnable);
        long delay = ReaderRuntimePolicy.autoPageDelayMillis(autoPageSeconds,
                activityResumed, currentBook != null, readerScroll != null,
                searchOpen, temporarySearchReading);
        if (delay == ReaderRuntimePolicy.NO_AUTO_PAGE_DELAY) return;
        mainHandler.postDelayed(autoPageRunnable, delay);
    }

    private void cancelAutoPage() {
        mainHandler.removeCallbacks(autoPageRunnable);
    }

    private void disableAutoPage() {
        autoPageSeconds = AutoPageOptions.OFF;
        cancelAutoPage();
        refreshAutoPageButton();
    }

    private ImageButton makeIconButton() {
        ImageButton button = new ImageButton(this);
        UiKit.styleIconButton(this,button,isDarkTheme(appTheme())?UiKit.DARK_TEXT:UiKit.LIGHT_TEXT,Color.TRANSPARENT,UiKit.CONTROL_RADIUS);
        button.setPadding(dp(12), dp(12), dp(12), dp(12));
        button.setColorFilter(isDarkTheme(appTheme()) ? UiKit.DARK_TEXT : UiKit.LIGHT_TEXT);
        return button;
    }

    private int backgroundColor(int theme) {
        if (theme == THEME_LIGHT) return UiKit.LIGHT_BACKGROUND;
        if (theme == THEME_DARK) return UiKit.DARK_BACKGROUND;
        return UiKit.LIGHT_BACKGROUND;
    }

    private int appTheme() { return readingPreferences.appTheme(); }
    private void setAppTheme(int theme) { readingPreferences.setAppTheme(theme); }
    private boolean readingKeepScreenOn() { return readingPreferences.readingKeepScreenOn(); }
    private void setReadingKeepScreenOn(boolean enabled) { readingPreferences.setReadingKeepScreenOn(enabled); }
    private int readingAutoPageInterval() { return readingPreferences.readingAutoPageInterval(); }
    private void setReadingAutoPageInterval(int seconds) { readingPreferences.setReadingAutoPageInterval(seconds); }
    private int readingSensitivity() { return readingPreferences.readingSensitivity(); }
    private void setReadingSensitivity(int sensitivity) { readingPreferences.setReadingSensitivity(sensitivity); }
    private int readingFontFamily() { return readingPreferences.readingFontFamily(); }
    private void setReadingFontFamily(int family) { readingPreferences.setReadingFontFamily(family); }
    private float readingFontSize() { return readingPreferences.readingFontSize(); }
    private void setReadingFontSize(float size) { readingPreferences.setReadingFontSize(size); }
    private float readingLineSpacingRatio() { return readingPreferences.readingLineSpacingRatio(); }
    private void setReadingLineSpacingRatio(float ratio) { readingPreferences.setReadingLineSpacingRatio(ratio); }

    private boolean isDarkTheme(int theme) {
        return ReaderDisplayPolicy.isDarkTheme(theme);
    }

    private int textColor(int theme) {
        if (theme == THEME_LIGHT) return UiKit.LIGHT_TEXT;
        if (theme == THEME_DARK) return UiKit.DARK_TEXT;
        return UiKit.LIGHT_TEXT;
    }

    private void applyWindowColors(int theme) {
        getWindow().setStatusBarColor(backgroundColor(theme));
        getWindow().setNavigationBarColor(backgroundColor(theme));
        int flags = getWindow().getDecorView().getSystemUiVisibility();
        if (theme == THEME_DARK) {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        } else {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    private boolean isSystemNight() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private void normalizeStoredSystemTheme() {
        readingPreferences.normalizeSystemTheme(isSystemNight());
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        }
        String fallback = uri.getLastPathSegment();
        return fallback == null ? null : new File(fallback).getName();
    }

    private String getVersionText() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            long build = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            return "v" + info.versionName + " build " + build;
        } catch (Exception ignored) {
            return "v0.9.0 build 54";
        }
    }

    private String getVersionName() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return info.versionName == null ? "0.0.0" : info.versionName;
        } catch (Exception ignored) {
            return "0.0.0";
        }
    }

    private String formatFileSize(long bytes) {
        return TextFileUtils.formatFileSize(bytes);
    }

    private void loadBooks() {
        library.load();
    }

    private boolean saveBooks() {
        booksSavePending = false;
        mainHandler.removeCallbacks(booksSaveRunnable);
        Book preservedBook = temporarySearchReading && searchSession != null ? currentBook : null;
        long preservedOffset = preservedBook == null ? 0L : searchSession.returnOffset;
        float preservedProgress = preservedBook == null ? 0f : searchSession.returnProgress;
        boolean saved=library.save(preservedBook, preservedOffset, preservedProgress);
        if (saved && syncCoordinator != null) {
            syncCoordinator.onLibrarySaved(books, preservedBook, preservedOffset,
                    preservedBook == null ? 0L : searchSession.returnUpdatedAt);
        }
        return saved;
    }

    private void scheduleBooksSave() {
        booksSavePending = true;
        mainHandler.removeCallbacks(booksSaveRunnable);
        mainHandler.postDelayed(booksSaveRunnable, BOOK_PROGRESS_SAVE_DELAY_MS);
    }

    private void flushScheduledBooksSave() {
        if (!booksSavePending) return;
        mainHandler.removeCallbacks(booksSaveRunnable);
        booksSavePending = false;
        saveBooks();
    }

    private static class CacheWindowLoad {
        final long fileSize;
        final long targetOffset;
        final CacheCombineStack combineStack;
        final CombinedCacheSnapshot cache;

        CacheWindowLoad(long fileSize, long targetOffset, CacheCombineStack combineStack,
                        CombinedCacheSnapshot cache) {
            this.fileSize = fileSize;
            this.targetOffset = targetOffset;
            this.combineStack = combineStack;
            this.cache = cache;
        }
    }

}
