# ZnipeTube Customizations & Upstream Merge Guide

This repository is a fork (`xhemo/newtube`, branch `znipetube`) of `aleixrodriala/newtube` (`upstream/main`).

## How to update from upstream later (e.g. when YouTube breaks)

1. Fetch upstream and update `main`:
   ```bash
   git fetch upstream
   git checkout main
   git merge --ff-only upstream/main
   git submodule update --init --recursive
   ```
2. Merge `main` into `znipetube`:
   ```bash
   git checkout znipetube
   git merge main
   ```
   *(If a conflict occurs in `MediaServiceCore` or `SharedModules`, only the submodule pointer in `main` moves — `git submodule update --init --recursive` handles it cleanly because we never modified the submodules.)*
3. Rebuild the signed release APK:
   ```bash
   .\gradlew.bat :smarttubetv:assembleStmobileRelease
   ```
   Output APKs land in `smarttubetv/build/outputs/renamed_apks/stmobileRelease/ZnipeTube_<version>_<abi>.apk`.

---

## Summary of ZnipeTube changes (search `ZNIPETUBE` in the repo)

1. **Parallel Install & Branding**
   - `smarttubetv/build.gradle`: `applicationId "io.github.xhemo.znipetube"`, output filename `ZnipeTube_<version>_<abi>.apk`
   - `smarttubetv/src/main/res/values/strings.xml` & `smarttubetv/src/stmobile/res/values/strings_mobile.xml`: `app_name` = `ZnipeTube`
   - Local release signing via gitignored `keystore.properties` + `znipetube.jks`

2. **In-App Updater Disabled**
   - `smarttubetv/build.gradle`: `buildConfigField "boolean", "IN_APP_UPDATES", "false"`
   - `smarttubetv/src/stmobile/java/com/newtube/mobile/update/AppUpdates.java`: guards `refreshForScreen()` and `check()` when `!BuildConfig.IN_APP_UPDATES`

3. **Hidden Downloads (Not in Phone Gallery)**
   - `smarttubetv/src/stmobile/java/com/newtube/mobile/downloads/DownloadStorage.java`: writes downloads to app-private storage (`Android/data/io.github.xhemo.znipetube/files/downloads/` with `.nomedia`) instead of `MediaStore`
   - `smarttubetv/src/stmobile/res/xml/znipe_download_paths.xml` & `smarttubetv/src/stmobile/AndroidManifest.xml`: dedicated `FileProvider` (`${applicationId}.downloads_provider`) for sharing

4. **Offline Download-Folder Next/Previous (Player + Android Auto / MediaSession)**
   - `common/.../Video.java`: `isDownloadPlayback()` (`downloadId != null && isLocal()`)
   - `common/.../VideoDownloads.java` & `smarttubetv/.../DownloadsBridge.java`: `listPlayableVideos()` and `adjacentDownload(...)`
   - `common/.../SuggestionsController.java`: skips online `/next` for download playback, binds local Downloads list as suggestions, and routes `getNext()` / `getPrevious()` / `hasPrevious()` to `VideoDownloads.adjacentDownload`
   - `common/.../VideoLoaderController.java`: skips network prefetch/waitMetadataSync for download playback and supports `PLAYBACK_MODE_LIST`

5. **Playlist Batch Video Download & Auto-Sync**
   - `smarttubetv/.../PlaylistBatchDownloader.java` + `dialog_playlist_download_progress.xml`
   - `smarttubetv/.../PlaylistHeaderAdapter.java`, `MobileChannelUploadsActivity.java`, `item_mobile_playlist_header.xml`: Download button in playlist header
   - `smarttubetv/.../DownloadItem.java`, `DownloadOptions.java`, `DownloadJob.java`: deferred format resolution (`targetMaxHeight`, default `1080p`), prefers H.264 `avc1` and falls back to MP4-muxable HEVC (`hvc1`/`hev1`) or AV1 (`av01`, API 29+) when `avc1` stops at 720p
   - `common/.../AppDialogUtil.java`, `VideoMenuPresenter.java`, `MediaServiceManager.java`, `DownloadsBridge.java`: auto-enqueues video download when saved to a playlist, and deletes matching local download in background when removed from a playlist

6. **Downloads Sorting, Shuffle, Search, Drag-Reorder, Multi-Select & List/Grid View**
   - `smarttubetv/.../DownloadRegistry.java`: persists sort mode (`SORT_NEWEST`, `SORT_OLDEST`, `SORT_TITLE`, `SORT_TITLE_DESC`, `SORT_CUSTOM`, `SORT_SHUFFLE`), `shuffleOrder()`, custom drag order, and view mode (`VIEW_GRID`, `VIEW_LIST`)
   - `smarttubetv/.../DownloadMenu.java`: Move to top / up / down actions; single-item delete reuses `DownloadsBridge.confirmAndDelete(...)` with the optional "Also remove from my playlists" checkbox
   - `smarttubetv/.../DownloadsBridge.java`: `computeStorageSummary()`, `listUpNextFor()`, `confirmAndDelete(...)`, `deleteBatch(downloadIds, removeFromPlaylists, callback)`
   - `smarttubetv/.../VideoCardAdapter.java`, `item_video_list.xml`, `item_video_card.xml`, `MobileBrowseActivity.java`, `activity_mobile_browse.xml`, `MiniPlayerBridge.java`, `MobilePlaybackActivity.java`, `common/.../PlaybackPresenter.java`: decluttered Downloads bar (Normal: sort pill with ascending/descending choices + Search + 1-tap Shuffle + Grid/List toggle + overflow menu; Search mode: live local title/channel filter; Reorder mode: drag-to-reorder + Done; Multi-Select mode: select cards/All/Delete all with optional YouTube playlist removal), tapping a download plays in the docked Mini-Player first (opening the full watch page only when tapping the Mini-Player), storage usage summary, and Download-folder Next/Prev + "Up next · Downloads" queue ordering
