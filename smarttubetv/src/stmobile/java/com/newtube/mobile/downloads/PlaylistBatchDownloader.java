package com.newtube.mobile.downloads;

import android.app.Activity;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import com.newtube.mobile.ui.common.MobileSnackbar;
import com.newtube.mobile.ui.common.ShortsFilter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.reactivex.rxjava3.disposables.Disposable;

/**
 * ZNIPETUBE: Batch video downloader for playlists.
 *
 * <p>Collects all pages of the opened playlist, asks the user once for the target video quality,
 * queues each missing video through {@link MobileDownloadService}, and displays a live progress
 * dialog with overall + per-video progress bars (can also continue in the background).
 */
public final class PlaylistBatchDownloader {
    private static final int MAX_CONTINUATION_PAGES = 25;
    private static final int[] QUALITY_HEIGHTS = {0, 1080, 720, 480, 360};
    private static final int DEFAULT_MAX_HEIGHT = 1080;
    private static final int DEFAULT_QUALITY_INDEX = 1; // 1080p
    static final String PREFS_NAME = "znipe_download_prefs";
    private static final String KEY_PREFERRED_MAX_HEIGHT = "preferred_max_height_v2";

    private static final List<DownloadItem> sActiveBatch = new ArrayList<>();
    @Nullable private static String sActiveTitle;

    private PlaylistBatchDownloader() {
    }

    public static int getPreferredMaxHeight(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_PREFERRED_MAX_HEIGHT, DEFAULT_MAX_HEIGHT);
    }

    private static void savePreferredMaxHeight(Context context, int maxHeight) {
        context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_PREFERRED_MAX_HEIGHT, maxHeight)
                .apply();
    }

    public static void start(Activity activity,
                             List<Video> loadedVideos,
                             @Nullable VideoGroup lastGroup,
                             @Nullable CharSequence playlistTitle) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        if (hasRunningItems()) {
            showProgressDialog(activity, sActiveTitle != null ? sActiveTitle : stringTitle(playlistTitle),
                    new ArrayList<>(sActiveBatch));
            return;
        }

        List<Video> seed = new ArrayList<>(loadedVideos != null ? loadedVideos : java.util.Collections.emptyList());
        if (lastGroup != null && lastGroup.getMediaGroup() != null && lastGroup.getNextPageKey() != null) {
            collectRemainingPages(activity, seed, lastGroup, stringTitle(playlistTitle));
        } else {
            prepareQualityPicker(activity, seed, stringTitle(playlistTitle));
        }
    }

    private static boolean hasRunningItems() {
        for (DownloadItem item : sActiveBatch) {
            if (item.isActive()) {
                return true;
            }
        }
        return false;
    }

    private static String stringTitle(@Nullable CharSequence title) {
        return title != null && title.length() > 0 ? title.toString() : "";
    }

    private static void collectRemainingPages(Activity activity,
                                              List<Video> collected,
                                              VideoGroup anchor,
                                              String title) {
        final boolean[] cancelled = {false};
        final Disposable[] currentCall = {null};

        ProgressBar spinner = new ProgressBar(activity);
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        spinner.setPadding(pad, pad, pad, pad);

        AlertDialog loadingDialog = new MaterialAlertDialogBuilder(activity, R.style.MobileCastCodeDialog)
                .setTitle(title.isEmpty() ? activity.getString(R.string.mobile_playlist_download_all) : title)
                .setMessage(activity.getString(R.string.mobile_playlist_dl_loading, collected.size()))
                .setView(spinner)
                .setNegativeButton(R.string.cancel, (d, w) -> {
                    cancelled[0] = true;
                    RxHelper.disposeActions(currentCall[0]);
                })
                .setOnCancelListener(d -> {
                    cancelled[0] = true;
                    RxHelper.disposeActions(currentCall[0]);
                })
                .create();
        loadingDialog.show();

        fetchNextPage(activity, loadingDialog, collected, anchor, 0, cancelled, currentCall, title);
    }

    private static void fetchNextPage(Activity activity,
                                      AlertDialog loadingDialog,
                                      List<Video> collected,
                                      VideoGroup group,
                                      int pageCount,
                                      boolean[] cancelled,
                                      Disposable[] currentCall,
                                      String title) {
        if (cancelled[0] || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        MediaGroup mediaGroup = group != null ? group.getMediaGroup() : null;
        if (mediaGroup == null || mediaGroup.getNextPageKey() == null || pageCount >= MAX_CONTINUATION_PAGES) {
            loadingDialog.dismiss();
            prepareQualityPicker(activity, collected, title);
            return;
        }

        currentCall[0] = YouTubeServiceManager.instance().getContentService()
                .continueGroupObserve(mediaGroup)
                .subscribe(nextMediaGroup -> {
                    if (cancelled[0] || activity.isFinishing() || activity.isDestroyed()) {
                        return;
                    }
                    VideoGroup nextGroup = VideoGroup.from(group, nextMediaGroup);
                    List<Video> shown = ShortsFilter.withoutShorts(nextGroup.getVideos());
                    if (shown != null) {
                        collected.addAll(shown);
                    }
                    loadingDialog.setMessage(activity.getString(R.string.mobile_playlist_dl_loading, collected.size()));
                    fetchNextPage(activity, loadingDialog, collected, nextGroup, pageCount + 1,
                            cancelled, currentCall, title);
                }, error -> {
                    if (!cancelled[0] && !activity.isFinishing() && !activity.isDestroyed()) {
                        loadingDialog.dismiss();
                        prepareQualityPicker(activity, collected, title);
                    }
                });
    }

    private static void prepareQualityPicker(Activity activity, List<Video> rawVideos, String title) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        Map<String, Video> uniquePlayable = new LinkedHashMap<>();
        for (Video video : rawVideos) {
            if (video != null && video.hasVideo() && !video.isLive && !video.isUpcoming
                    && video.videoId != null && !uniquePlayable.containsKey(video.videoId)) {
                uniquePlayable.put(video.videoId, video);
            }
        }

        if (uniquePlayable.isEmpty()) {
            MobileSnackbar.show(activity, R.string.mobile_playlist_dl_no_videos);
            return;
        }

        DownloadRegistry registry = DownloadRegistry.instance(activity);
        DownloadStorage storage = new DownloadStorage(activity);
        List<Video> toDownload = new ArrayList<>();
        int skippedCount = 0;

        for (Video video : uniquePlayable.values()) {
            DownloadItem done = registry.findDone(video.videoId, DownloadOption.KIND_VIDEO);
            boolean alreadyDone = done != null && storage.exists(done.outputUri);
            boolean alreadyActive = registry.findActive(video.videoId) != null;
            if (alreadyDone || alreadyActive) {
                skippedCount++;
            } else {
                toDownload.add(video);
            }
        }

        if (toDownload.isEmpty()) {
            MobileSnackbar.show(activity, R.string.mobile_playlist_dl_nothing_new);
            return;
        }

        showQualityDialog(activity, title, toDownload, skippedCount);
    }

    private static void showQualityDialog(Activity activity,
                                          String playlistTitle,
                                          List<Video> toDownload,
                                          int skippedCount) {
        String[] labels = {
                activity.getString(R.string.mobile_playlist_dl_quality_best),
                "1080p (Full HD)",
                "720p (HD)",
                "480p",
                "360p"
        };
        int preferredHeight = getPreferredMaxHeight(activity);
        int initialIndex = DEFAULT_QUALITY_INDEX;
        for (int i = 0; i < QUALITY_HEIGHTS.length; i++) {
            if (QUALITY_HEIGHTS[i] == preferredHeight) {
                initialIndex = i;
                break;
            }
        }
        final int[] selected = {initialIndex};

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity, R.style.MobileCastCodeDialog)
                .setTitle(activity.getString(R.string.mobile_playlist_dl_pick_title, toDownload.size()))
                .setSingleChoiceItems(labels, initialIndex, (dialog, which) -> selected[0] = which)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.mobile_playlist_dl_start, (dialog, which) -> {
                    int maxHeight = QUALITY_HEIGHTS[selected[0]];
                    savePreferredMaxHeight(activity, maxHeight);
                    enqueueAndShowProgress(activity, playlistTitle, toDownload, maxHeight);
                });

        if (skippedCount > 0) {
            builder.setMessage(activity.getString(R.string.mobile_playlist_dl_pick_subtitle_skip, skippedCount));
        }

        builder.show();
    }

    private static void enqueueAndShowProgress(Activity activity,
                                               String playlistTitle,
                                               List<Video> toDownload,
                                               int maxHeight) {
        List<DownloadItem> batch = new ArrayList<>(toDownload.size());
        for (Video video : toDownload) {
            String videoTitle = video.getTitle() != null && !video.getTitle().isEmpty()
                    ? video.getTitle() : video.videoId;
            String cardImage = video.getCardImageUrl();
            String thumb = cardImage != null && cardImage.startsWith("http") ? cardImage
                    : "https://i.ytimg.com/vi/" + video.videoId + "/hqdefault.jpg";

            DownloadItem item = DownloadItem.createBatchVideo(
                    video.videoId, videoTitle, video.getAuthor(), thumb, maxHeight);
            batch.add(item);
            MobileDownloadService.enqueue(activity, item);
        }

        sActiveBatch.clear();
        sActiveBatch.addAll(batch);
        sActiveTitle = playlistTitle;
        showProgressDialog(activity, playlistTitle, batch);
    }

    private static void showProgressDialog(Activity activity, String playlistTitle, List<DownloadItem> batch) {
        if (activity.isFinishing() || activity.isDestroyed() || batch.isEmpty()) {
            return;
        }

        Context appContext = activity.getApplicationContext();
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_playlist_download_progress, null);
        TextView overallText = view.findViewById(R.id.playlist_dl_overall_text);
        ProgressBar overallBar = view.findViewById(R.id.playlist_dl_overall_bar);
        TextView currentTitle = view.findViewById(R.id.playlist_dl_current_title);
        TextView currentStatus = view.findViewById(R.id.playlist_dl_current_status);
        ProgressBar currentBar = view.findViewById(R.id.playlist_dl_current_bar);
        TextView failedText = view.findViewById(R.id.playlist_dl_failed_text);

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity, R.style.MobileCastCodeDialog)
                .setTitle(playlistTitle.isEmpty()
                        ? activity.getString(R.string.mobile_playlist_dl_progress_title) : playlistTitle)
                .setView(view)
                .setPositiveButton(R.string.mobile_playlist_dl_background, null)
                .setNegativeButton(R.string.mobile_playlist_dl_cancel_all, (d, w) -> cancelBatch(appContext, batch))
                .create();

        DownloadRegistry registry = DownloadRegistry.instance(appContext);
        final DownloadRegistry.Listener[] listenerHolder = new DownloadRegistry.Listener[1];

        Runnable updateUi = () -> {
            if (!dialog.isShowing()) {
                return;
            }
            int total = batch.size();
            int done = 0;
            int failed = 0;
            DownloadItem active = null;
            int activeIndex = -1;
            int points = 0;

            for (int i = 0; i < total; i++) {
                DownloadItem item = batch.get(i);
                if (item.isDone()) {
                    done++;
                    points += 100;
                } else if (item.isFailed()) {
                    failed++;
                    points += 100;
                } else {
                    if (active == null) {
                        active = item;
                        activeIndex = i;
                    }
                    if (item.state == DownloadItem.STATE_PROCESSING) {
                        points += 95;
                    } else if (item.state == DownloadItem.STATE_DOWNLOADING) {
                        points += Math.max(0, item.progressPercent());
                    }
                }
            }

            int finished = done + failed;
            int overallPercent = total > 0 ? Math.min(100, points / total) : 100;
            overallBar.setIndeterminate(false);
            overallBar.setProgress(overallPercent);

            if (failed > 0) {
                failedText.setVisibility(View.VISIBLE);
                failedText.setText(activity.getString(R.string.mobile_playlist_dl_failed_count, failed));
            } else {
                failedText.setVisibility(View.GONE);
            }

            if (finished >= total || active == null) {
                dialog.setTitle(R.string.mobile_playlist_dl_finished_title);
                overallText.setText(activity.getString(R.string.mobile_playlist_dl_finished_summary, done, total));
                currentTitle.setVisibility(View.GONE);
                currentStatus.setVisibility(View.GONE);
                currentBar.setVisibility(View.GONE);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setVisibility(View.GONE);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setText(R.string.mobile_playlist_dl_done);
            } else {
                int displayPosition = Math.min(total, (activeIndex >= 0 ? activeIndex : finished) + 1);
                overallText.setText(activity.getString(R.string.mobile_playlist_dl_overall, displayPosition, total, done));
                currentTitle.setVisibility(View.VISIBLE);
                currentStatus.setVisibility(View.VISIBLE);
                currentBar.setVisibility(View.VISIBLE);
                currentTitle.setText(active.title);
                currentStatus.setText(DownloadProgressText.of(appContext, active));

                if (active.state == DownloadItem.STATE_PROCESSING || active.state == DownloadItem.STATE_QUEUED) {
                    currentBar.setIndeterminate(true);
                } else {
                    int pct = active.progressPercent();
                    currentBar.setIndeterminate(pct < 0);
                    if (pct >= 0) {
                        currentBar.setProgress(pct);
                    }
                }
            }
        };

        listenerHolder[0] = updateUi::run;
        dialog.setOnShowListener(d -> {
            registry.addListener(listenerHolder[0]);
            updateUi.run();
        });
        dialog.setOnDismissListener(d -> registry.removeListener(listenerHolder[0]));
        dialog.show();
    }

    private static void cancelBatch(Context context, List<DownloadItem> batch) {
        for (DownloadItem item : batch) {
            if (item.isActive()) {
                MobileDownloadService.cancel(context, item);
            }
        }
        sActiveBatch.clear();
        sActiveTitle = null;
    }
}
