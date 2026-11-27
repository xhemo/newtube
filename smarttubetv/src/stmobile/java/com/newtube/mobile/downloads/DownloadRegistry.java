package com.newtube.mobile.downloads;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The process-wide list of downloads, persisted as one JSON file under the app's files dir.
 *
 * <p>Everything the Downloads screen and the notification show comes from here; the service
 * mutates items and calls {@link #notifyChanged}. Listeners are always called on the main
 * thread. Writes are coalesced onto a single background thread.
 *
 * <p>An item found DOWNLOADING or PROCESSING when the registry loads was interrupted by a
 * process death: it is marked failed-retryable, and its part files keep whatever was fetched
 * so a Retry resumes rather than restarts.
 */
public final class DownloadRegistry {
    private static final String TAG = DownloadRegistry.class.getSimpleName();
    private static final String FILE_NAME = "registry.json";
    private static final String KEY_SORT_MODE = "downloads_sort_mode";
    private static final String KEY_VIEW_MODE = "downloads_view_mode";

    public static final int SORT_NEWEST = 0;
    public static final int SORT_OLDEST = 1;
    public static final int SORT_TITLE = 2;
    public static final int SORT_CUSTOM = 3;
    public static final int SORT_SHUFFLE = 4;
    public static final int SORT_TITLE_DESC = 5;

    public static final int VIEW_GRID = 0;
    public static final int VIEW_LIST = 1;

    public interface Listener {
        void onDownloadsChanged();
    }

    private static volatile DownloadRegistry sInstance;

    private final Context mContext;
    private final List<DownloadItem> mItems = new ArrayList<>();
    private final List<Listener> mListeners = new CopyOnWriteArrayList<>();
    private final ExecutorService mWriter = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "newtube-downloads-registry");
        t.setDaemon(true);
        return t;
    });
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final Runnable mNotify = this::dispatchChanged;
    private boolean mNotifyPending;

    public static DownloadRegistry instance(Context context) {
        if (sInstance == null) {
            synchronized (DownloadRegistry.class) {
                if (sInstance == null) {
                    sInstance = new DownloadRegistry(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private DownloadRegistry(Context context) {
        mContext = context;
        load();
    }

    public static File dir(Context context) {
        File dir = new File(context.getFilesDir(), "downloads");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    /** Temporary parts live in the cache dir: the system may reclaim them, a Retry re-fetches. */
    public static File partsDir(Context context) {
        File dir = new File(context.getCacheDir(), "downloads");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    public synchronized List<DownloadItem> items() {
        return new ArrayList<>(mItems);
    }

    /** Newest first, the order the screen shows by default. */
    public synchronized List<DownloadItem> itemsNewestFirst() {
        List<DownloadItem> result = new ArrayList<>(mItems);
        java.util.Collections.sort(result, (a, b) -> Long.compare(b.createdAt, a.createdAt));
        return result;
    }

    /** ZNIPETUBE: Items ordered according to the user's selected sort mode (or custom drag order). */
    public synchronized List<DownloadItem> itemsSorted() {
        int mode = getSortMode();
        List<DownloadItem> result = new ArrayList<>(mItems);
        switch (mode) {
            case SORT_OLDEST:
                java.util.Collections.sort(result, (a, b) -> Long.compare(a.createdAt, b.createdAt));
                return result;
            case SORT_TITLE:
                java.util.Collections.sort(result, (a, b) -> {
                    String ta = a.title != null ? a.title : "";
                    String tb = b.title != null ? b.title : "";
                    return String.CASE_INSENSITIVE_ORDER.compare(ta, tb);
                });
                return result;
            case SORT_TITLE_DESC:
                java.util.Collections.sort(result, (a, b) -> {
                    String ta = a.title != null ? a.title : "";
                    String tb = b.title != null ? b.title : "";
                    return String.CASE_INSENSITIVE_ORDER.compare(tb, ta);
                });
                return result;
            case SORT_CUSTOM:
            case SORT_SHUFFLE:
                return result;
            case SORT_NEWEST:
            default:
                java.util.Collections.sort(result, (a, b) -> Long.compare(b.createdAt, a.createdAt));
                return result;
        }
    }

    public int getSortMode() {
        return prefs().getInt(KEY_SORT_MODE, SORT_NEWEST);
    }

    public void setSortMode(int mode) {
        prefs().edit().putInt(KEY_SORT_MODE, mode).apply();
        notifyChanged();
    }

    public int getViewMode() {
        return prefs().getInt(KEY_VIEW_MODE, VIEW_GRID);
    }

    public void setViewMode(int mode) {
        prefs().edit().putInt(KEY_VIEW_MODE, mode).apply();
    }

    public void applyCustomOrder(List<String> orderedIds) {
        synchronized (this) {
            List<DownloadItem> reordered = new ArrayList<>(mItems.size());
            List<DownloadItem> remaining = new ArrayList<>(mItems);
            for (String id : orderedIds) {
                for (int i = 0; i < remaining.size(); i++) {
                    if (remaining.get(i).id.equals(id)) {
                        reordered.add(remaining.remove(i));
                        break;
                    }
                }
            }
            reordered.addAll(remaining);
            mItems.clear();
            mItems.addAll(reordered);
        }
        prefs().edit().putInt(KEY_SORT_MODE, SORT_CUSTOM).apply();
        notifyChanged();
    }

    /** ZNIPETUBE: Freshly shuffles download order, persists it, and activates SORT_SHUFFLE. */
    public void shuffleOrder() {
        synchronized (this) {
            if (mItems.size() > 1) {
                String previousFirstId = mItems.get(0).id;
                Collections.shuffle(mItems);
                if (mItems.get(0).id.equals(previousFirstId)) {
                    Collections.swap(mItems, 0, 1);
                }
            }
        }
        prefs().edit().putInt(KEY_SORT_MODE, SORT_SHUFFLE).apply();
        notifyChanged();
    }

    public void moveToTop(String id) {
        List<DownloadItem> current = itemsSorted();
        int idx = indexOfId(current, id);
        if (idx <= 0) {
            if (idx == 0 && getSortMode() != SORT_CUSTOM) {
                applyCustomOrder(idsOf(current));
            }
            return;
        }
        DownloadItem moved = current.remove(idx);
        current.add(0, moved);
        applyCustomOrder(idsOf(current));
    }

    public void moveBy(String id, int delta) {
        List<DownloadItem> current = itemsSorted();
        int idx = indexOfId(current, id);
        if (idx < 0) {
            return;
        }
        int target = Math.max(0, Math.min(current.size() - 1, idx + delta));
        if (target == idx) {
            return;
        }
        DownloadItem moved = current.remove(idx);
        current.add(target, moved);
        applyCustomOrder(idsOf(current));
    }

    private static int indexOfId(List<DownloadItem> items, String id) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id.equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private static List<String> idsOf(List<DownloadItem> items) {
        List<String> ids = new ArrayList<>(items.size());
        for (DownloadItem item : items) {
            ids.add(item.id);
        }
        return ids;
    }

    private SharedPreferences prefs() {
        return mContext.getSharedPreferences(PlaylistBatchDownloader.PREFS_NAME, Context.MODE_PRIVATE);
    }

    @Nullable
    public synchronized DownloadItem find(String id) {
        for (DownloadItem item : mItems) {
            if (item.id.equals(id)) {
                return item;
            }
        }
        return null;
    }

    /** A finished download of this video, if any - so the picker can say "already downloaded". */
    @Nullable
    public synchronized DownloadItem findDone(String videoId, int kind) {
        for (DownloadItem item : mItems) {
            if (item.isDone() && item.videoId.equals(videoId) && item.kind == kind) {
                return item;
            }
        }
        return null;
    }

    /** The queued/running download of this video, if any - video file or audio track alike. */
    @Nullable
    public synchronized DownloadItem findActive(String videoId) {
        for (DownloadItem item : mItems) {
            if (item.isActive() && item.videoId.equals(videoId)) {
                return item;
            }
        }
        return null;
    }

    @Nullable
    public synchronized DownloadItem nextQueued() {
        for (DownloadItem item : mItems) {
            if (item.state == DownloadItem.STATE_QUEUED && !item.cancelRequested) {
                return item;
            }
        }
        return null;
    }

    public synchronized boolean hasActive() {
        for (DownloadItem item : mItems) {
            if (item.isActive()) {
                return true;
            }
        }
        return false;
    }

    public void add(DownloadItem item) {
        synchronized (this) {
            int mode = getSortMode();
            if (mode == SORT_CUSTOM || mode == SORT_SHUFFLE) {
                mItems.add(0, item);
            } else {
                mItems.add(item);
            }
        }
        notifyChanged();
    }

    public void remove(DownloadItem item) {
        synchronized (this) {
            mItems.remove(item);
        }
        notifyChanged();
    }

    public void addListener(Listener listener) {
        mListeners.add(listener);
    }

    public void removeListener(Listener listener) {
        mListeners.remove(listener);
    }

    /** Persists and tells listeners; safe from any thread, coalesced per main-loop turn. */
    public void notifyChanged() {
        persist();
        synchronized (mNotify) {
            if (mNotifyPending) {
                return;
            }
            mNotifyPending = true;
        }
        mMain.post(mNotify);
    }

    private void dispatchChanged() {
        synchronized (mNotify) {
            mNotifyPending = false;
        }
        for (Listener listener : mListeners) {
            listener.onDownloadsChanged();
        }
    }

    // ---------------------------------------------------------------------------------
    // Persistence
    // ---------------------------------------------------------------------------------

    private File file() {
        return new File(dir(mContext), FILE_NAME);
    }

    private void load() {
        File file = file();
        if (!file.exists()) {
            return;
        }

        try {
            String text = readAll(file);
            JSONArray array = new JSONObject(text).optJSONArray("items");
            if (array == null) {
                return;
            }
            for (int i = 0; i < array.length(); i++) {
                DownloadItem item = DownloadItem.fromJson(array.getJSONObject(i));
                if (item.state == DownloadItem.STATE_DOWNLOADING || item.state == DownloadItem.STATE_PROCESSING
                        || item.state == DownloadItem.STATE_QUEUED) {
                    // Interrupted by a process death: nothing is running it any more.
                    item.state = DownloadItem.STATE_FAILED;
                    item.error = null;
                }
                mItems.add(item);
            }
        } catch (IOException | JSONException | RuntimeException e) {
            Log.e(TAG, "registry unreadable, starting empty: " + e);
        }
    }

    private static String readAll(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void persist() {
        final String snapshot;
        try {
            JSONArray array = new JSONArray();
            synchronized (this) {
                for (DownloadItem item : mItems) {
                    array.put(item.toJson());
                }
            }
            snapshot = new JSONObject().put("items", array).toString();
        } catch (JSONException e) {
            Log.e(TAG, "registry not persisted: " + e);
            return;
        }

        mWriter.execute(() -> {
            File target = file();
            File tmp = new File(target.getParentFile(), FILE_NAME + ".tmp");
            try (Writer writer = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                writer.write(snapshot);
            } catch (IOException e) {
                Log.e(TAG, "registry write failed: " + e);
                return;
            }
            if (!tmp.renameTo(target)) {
                Log.e(TAG, "registry rename failed");
            }
        });
    }
}
