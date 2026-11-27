package com.newtube.mobile.downloads;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.data.PlaylistInfo;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter;
import com.liskovsoft.smartyoutubetv2.common.misc.VideoDownloads;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.youtubeapi.service.YouTubeMediaItemService;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import com.newtube.mobile.ui.common.MobileSnackbar;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The phone's implementation of the shared {@link VideoDownloads.Handler} seam, and the one
 * place a {@link DownloadItem} is turned into the {@link Video} the rest of the app understands.
 *
 * <p>Cards are cached per download id and mutated in place on progress, so the Downloads grid
 * can be refreshed with {@code ACTION_SYNC} (a payloaded partial rebind) instead of a full
 * replace - the same trick that keeps the watched-progress bar from blinking the card.
 */
public final class DownloadsBridge implements VideoDownloads.Handler {
    private static volatile DownloadsBridge sInstance;

    private final Context mContext;
    private final Map<String, Video> mCards = new HashMap<>();

    public static DownloadsBridge instance(Context context) {
        if (sInstance == null) {
            synchronized (DownloadsBridge.class) {
                if (sInstance == null) {
                    sInstance = new DownloadsBridge(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private DownloadsBridge(Context context) {
        mContext = context;
    }

    public static void install(Context context) {
        VideoDownloads.setHandler(instance(context));
    }

    @Override
    public void requestDownload(Context context, Video video) {
        DownloadPicker.show(context, video);
    }

    @Override
    public void autoDownloadFromPlaylist(Context context, Video video) {
        if (video == null || video.videoId == null || !video.hasVideo()
                || video.isLive || video.isUpcoming || video.isLocal()) {
            return;
        }
        DownloadRegistry registry = DownloadRegistry.instance(mContext);
        DownloadStorage storage = new DownloadStorage(mContext);
        DownloadItem done = registry.findDone(video.videoId, DownloadOption.KIND_VIDEO);
        if ((done != null && storage.exists(done.outputUri)) || registry.findActive(video.videoId) != null) {
            return;
        }
        String title = video.getTitle() != null && !video.getTitle().isEmpty()
                ? video.getTitle() : video.videoId;
        String cardImage = video.getCardImageUrl();
        String thumb = cardImage != null && cardImage.startsWith("http") ? cardImage
                : "https://i.ytimg.com/vi/" + video.videoId + "/hqdefault.jpg";
        int maxHeight = PlaylistBatchDownloader.getPreferredMaxHeight(mContext);
        DownloadItem item = DownloadItem.createBatchVideo(
                video.videoId, title, video.getAuthor(), thumb, maxHeight);
        MobileDownloadService.enqueue(mContext, item);
    }

    @Override
    public void deleteByVideoId(Context context, String videoId) {
        if (videoId == null) {
            return;
        }
        DownloadRegistry registry = DownloadRegistry.instance(mContext);
        for (DownloadItem item : registry.items()) {
            if (videoId.equals(item.videoId)) {
                if (item.isActive()) {
                    MobileDownloadService.cancel(mContext, item);
                }
                DownloadMenu.delete(mContext, item);
            }
        }
    }

    public interface BatchDeleteCallback {
        void onFinished(int deletedDownloads, int removedFromPlaylists);
    }

    @Nullable
    private static Activity findActivity(@Nullable Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) {
                return (Activity) context;
            }
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    /**
     * ZNIPETUBE: Shows a confirmation dialog (with optional "also remove from playlists" checkbox)
     * before deleting one, selected, or all downloads.
     */
    public static void confirmAndDelete(@Nullable Context context,
                                        @Nullable Collection<String> targetDownloadIds,
                                        @Nullable Runnable onConfirmed) {
        if (context == null || targetDownloadIds == null || targetDownloadIds.isEmpty()) {
            return;
        }
        Activity activity = findActivity(context);
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            if (onConfirmed != null) {
                onConfirmed.run();
            }
            instance(context).deleteBatch(targetDownloadIds, false, null);
            return;
        }

        int padH = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        int padTop = Math.round(12 * activity.getResources().getDisplayMetrics().density);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(padH, padTop, padH, 0);

        TextView msgView = new TextView(activity);
        msgView.setText(R.string.mobile_downloads_delete_confirm_msg);
        msgView.setTextColor(ContextCompat.getColor(activity, R.color.mobile_color_on_surface_secondary));
        msgView.setTextSize(14f);
        container.addView(msgView);

        boolean signedIn = isSignedIn();
        CheckBox removeFromPlaylistBox = new CheckBox(activity);
        removeFromPlaylistBox.setPadding(0, padTop, 0, 0);
        removeFromPlaylistBox.setText(signedIn
                ? R.string.mobile_downloads_also_remove_playlist
                : R.string.mobile_downloads_also_remove_playlist_signed_out);
        removeFromPlaylistBox.setEnabled(signedIn);
        removeFromPlaylistBox.setChecked(false);
        container.addView(removeFromPlaylistBox);

        int count = targetDownloadIds.size();
        String title = count == 1
                ? activity.getString(R.string.mobile_downloads_delete_confirm_one)
                : activity.getString(R.string.mobile_downloads_delete_confirm_many, count);
        Context appContext = activity.getApplicationContext();

        new MaterialAlertDialogBuilder(activity, R.style.MobileCastCodeDialog)
                .setTitle(title)
                .setView(container)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.mobile_downloads_delete_action, (dialog, which) -> {
                    boolean alsoPlaylists = signedIn && removeFromPlaylistBox.isChecked();
                    if (onConfirmed != null) {
                        onConfirmed.run();
                    }
                    instance(appContext).deleteBatch(targetDownloadIds, alsoPlaylists,
                            (deleted, removedFromPlaylists) -> {
                                if (removedFromPlaylists > 0) {
                                    MobileSnackbar.show(appContext, appContext.getString(
                                            R.string.mobile_downloads_deleted_and_unlisted,
                                            deleted, removedFromPlaylists), null, null);
                                } else if (deleted == 1) {
                                    MobileSnackbar.show(appContext, R.string.mobile_downloads_deleted_one_result);
                                } else if (deleted > 1) {
                                    MobileSnackbar.show(appContext, appContext.getString(
                                            R.string.mobile_downloads_deleted_result, deleted), null, null);
                                }
                            });
                })
                .show();
    }

    public static boolean isSignedIn() {
        try {
            return YouTubeServiceManager.instance().getSignInService().isSigned();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * ZNIPETUBE: Deletes multiple downloads by their download IDs and optionally removes
     * those videos from every user playlist that currently contains them.
     */
    public void deleteBatch(Collection<String> downloadIds, boolean removeFromPlaylists,
                            @Nullable BatchDeleteCallback callback) {
        if (downloadIds == null || downloadIds.isEmpty()) {
            if (callback != null) {
                new Handler(Looper.getMainLooper()).post(() -> callback.onFinished(0, 0));
            }
            return;
        }
        DownloadRegistry registry = DownloadRegistry.instance(mContext);
        Set<String> uniqueVideoIds = new LinkedHashSet<>();
        int deletedCount = 0;
        for (String id : downloadIds) {
            DownloadItem item = id != null ? registry.find(id) : null;
            if (item == null) {
                continue;
            }
            if (item.isActive()) {
                MobileDownloadService.cancel(mContext, item);
            }
            DownloadMenu.delete(mContext, item);
            deletedCount++;
            if (item.videoId != null && !item.videoId.isEmpty()) {
                uniqueVideoIds.add(item.videoId);
            }
        }
        int finalDeleted = deletedCount;
        Handler mainHandler = new Handler(Looper.getMainLooper());
        if (!removeFromPlaylists || uniqueVideoIds.isEmpty() || !isSignedIn()) {
            if (callback != null) {
                mainHandler.post(() -> callback.onFinished(finalDeleted, 0));
            }
            return;
        }
        AsyncTask.THREAD_POOL_EXECUTOR.execute(() -> {
            int playlistRemovals = 0;
            try {
                MediaItemService mediaItemService = YouTubeMediaItemService.instance();
                for (String videoId : uniqueVideoIds) {
                    try {
                        List<PlaylistInfo> playlists = mediaItemService
                                .getPlaylistsInfoObserve(videoId)
                                .blockingFirst();
                        if (playlists == null) {
                            continue;
                        }
                        for (PlaylistInfo info : playlists) {
                            if (info != null && info.isSelected() && info.getPlaylistId() != null) {
                                try {
                                    mediaItemService.removeFromPlaylistObserve(info.getPlaylistId(), videoId)
                                            .ignoreElements()
                                            .blockingAwait();
                                    playlistRemovals++;
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            int finalRemovals = playlistRemovals;
            mainHandler.post(() -> {
                if (finalRemovals > 0) {
                    try {
                        BrowsePresenter.instance(mContext).onPlaylistEdited();
                    } catch (Throwable ignored) {
                    }
                }
                if (callback != null) {
                    callback.onFinished(finalDeleted, finalRemovals);
                }
            });
        });
    }

    @Override
    public List<Video> listSectionVideos() {
        List<Video> result = new ArrayList<>();
        synchronized (mCards) {
            List<DownloadItem> items = DownloadRegistry.instance(mContext).itemsSorted();
            Map<String, Video> alive = new HashMap<>();
            for (DownloadItem item : items) {
                Video card = videoFor(item);
                alive.put(item.id, card);
                result.add(card);
            }
            mCards.clear();
            mCards.putAll(alive);
        }
        return result;
    }

    @Override
    public List<Video> listPlayableVideos() {
        List<Video> playable = new ArrayList<>();
        DownloadStorage storage = new DownloadStorage(mContext);
        for (Video card : listSectionVideos()) {
            if (card != null && card.isLocal() && card.hasVideo() && storage.exists(card.localUri)) {
                playable.add(card);
            }
        }
        return playable;
    }

    @Override
    public List<Video> listUpNextFor(@Nullable Video current) {
        List<Video> playable = listPlayableVideos();
        if (playable.isEmpty()) {
            return playable;
        }
        int currentIndex = current != null ? findDownloadIndex(playable, current) : -1;
        List<Video> upNext = new ArrayList<>(playable.size());
        if (currentIndex >= 0) {
            for (int offset = 1; offset < playable.size(); offset++) {
                upNext.add(playable.get((currentIndex + offset) % playable.size()));
            }
        } else {
            for (Video v : playable) {
                if (current == null || current.videoId == null || !current.videoId.equals(v.videoId)) {
                    upNext.add(v);
                }
            }
        }
        return upNext;
    }

    @Override
    @Nullable
    public Video adjacentDownload(@Nullable Video current, int step, boolean wrap) {
        if (current == null || step == 0) {
            return null;
        }
        List<Video> playable = listPlayableVideos();
        if (playable.isEmpty()) {
            return null;
        }
        int currentIndex = findDownloadIndex(playable, current);
        if (currentIndex < 0) {
            return playable.get(0);
        }
        if (playable.size() <= 1) {
            return null;
        }
        int targetIndex = currentIndex + step;
        if (wrap) {
            targetIndex = ((targetIndex % playable.size()) + playable.size()) % playable.size();
        } else if (targetIndex < 0 || targetIndex >= playable.size()) {
            return null;
        }
        return playable.get(targetIndex);
    }

    private static int findDownloadIndex(List<Video> playable, Video current) {
        if (current.downloadId != null) {
            for (int i = 0; i < playable.size(); i++) {
                if (current.downloadId.equals(playable.get(i).downloadId)) {
                    return i;
                }
            }
        }
        if (current.videoId != null) {
            for (int i = 0; i < playable.size(); i++) {
                if (current.videoId.equals(playable.get(i).videoId)) {
                    return i;
                }
            }
        }
        return -1;
    }

    public static final class StorageSummary {
        public final long downloadsBytes;
        public final long deviceUsedBytes;
        public final long deviceTotalBytes;

        StorageSummary(long downloadsBytes, long deviceUsedBytes, long deviceTotalBytes) {
            this.downloadsBytes = downloadsBytes;
            this.deviceUsedBytes = deviceUsedBytes;
            this.deviceTotalBytes = deviceTotalBytes;
        }
    }

    /** ZNIPETUBE: Computes size of local downloads plus device storage used/total. */
    public StorageSummary computeStorageSummary() {
        DownloadStorage storage = new DownloadStorage(mContext);
        long downloadsBytes = 0;
        for (DownloadItem item : DownloadRegistry.instance(mContext).items()) {
            if (item.isDone() && item.outputUri != null) {
                long size = storage.sizeOf(item.outputUri);
                if (size > 0) {
                    downloadsBytes += size;
                } else if (item.bytesTotal > 0) {
                    downloadsBytes += item.bytesTotal;
                }
            }
        }
        long totalBytes = 0;
        long usedBytes = 0;
        File dir = storage.statsDir();
        if (dir == null) {
            dir = mContext.getFilesDir();
        }
        if (dir != null) {
            try {
                StatFs stat = new StatFs(dir.getAbsolutePath());
                totalBytes = stat.getTotalBytes();
                long avail = stat.getAvailableBytes();
                usedBytes = Math.max(0L, totalBytes - avail);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return new StorageSummary(downloadsBytes, usedBytes, totalBytes);
    }

    @Override
    @Nullable
    public String localUriFor(String videoId) {
        DownloadItem item = DownloadRegistry.instance(mContext).findDone(videoId, DownloadOption.KIND_VIDEO);
        if (item == null || item.outputUri == null) {
            return null;
        }
        return new DownloadStorage(mContext).exists(item.outputUri) ? item.outputUri : null;
    }

    /** The registry entry behind a Downloads card, or null for any other card. */
    @Nullable
    public DownloadItem itemFor(@Nullable Video video) {
        if (video == null || video.downloadId == null) {
            return null;
        }
        return DownloadRegistry.instance(mContext).find(video.downloadId);
    }

    /** The card for an item - the same instance as long as the item lives, refreshed in place. */
    public Video videoFor(DownloadItem item) {
        Video card;
        synchronized (mCards) {
            card = mCards.get(item.id);
            if (card == null) {
                card = new Video();
                card.videoId = item.videoId;
                card.downloadId = item.id;
                card.title = item.title;
                card.author = item.author;
                mCards.put(item.id, card);
            }
        }
        sync(card, item);
        return card;
    }

    /** Refreshes every cached card from its item; returns the ones that exist. */
    public List<Video> syncCards() {
        List<Video> result = new ArrayList<>();
        DownloadRegistry registry = DownloadRegistry.instance(mContext);
        synchronized (mCards) {
            for (Map.Entry<String, Video> entry : mCards.entrySet()) {
                DownloadItem item = registry.find(entry.getKey());
                if (item != null) {
                    sync(entry.getValue(), item);
                    result.add(entry.getValue());
                }
            }
        }
        return result;
    }

    private void sync(Video card, DownloadItem item) {
        card.localUri = item.isDone() ? item.outputUri : null;
        card.cardImageUrl = item.thumbPath != null && new File(item.thumbPath).exists()
                ? Uri.fromFile(new File(item.thumbPath)).toString()
                : item.thumbUrl;

        String status = DownloadProgressText.of(mContext, item);
        card.secondTitle = item.author != null && !item.author.isEmpty()
                ? item.author + com.newtube.mobile.ui.common.MetaSeparator.DOT + status
                : status;

        // Every not-ready state carries a badge (and the thumbnail is dimmed by the card), so a
        // download never looks like a video that can be played yet.
        switch (item.state) {
            case DownloadItem.STATE_DONE:
                card.badge = item.durationMs > 0 ? DownloadOptions.formatDuration(item.durationMs) : null;
                card.percentWatched = -1;
                break;
            case DownloadItem.STATE_DOWNLOADING: {
                int percent = item.progressPercent();
                card.badge = percent >= 0 ? percent + "%" : mContext.getString(R.string.mobile_download_badge_downloading);
                card.percentWatched = Math.max(1, percent);
                break;
            }
            case DownloadItem.STATE_PROCESSING:
                card.badge = mContext.getString(R.string.mobile_download_state_processing);
                card.percentWatched = 100;
                break;
            case DownloadItem.STATE_FAILED:
                card.badge = mContext.getString(R.string.mobile_download_badge_failed);
                card.percentWatched = -1;
                break;
            case DownloadItem.STATE_QUEUED:
            default:
                card.badge = mContext.getString(R.string.mobile_download_badge_queued);
                card.percentWatched = -1;
                break;
        }
    }

}
