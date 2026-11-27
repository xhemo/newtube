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

5. **Playlist Batch Video Download**
   - `smarttubetv/.../PlaylistBatchDownloader.java` + `dialog_playlist_download_progress.xml`
   - `smarttubetv/.../PlaylistHeaderAdapter.java`, `MobileChannelUploadsActivity.java`, `item_mobile_playlist_header.xml`: Download button in playlist header
   - `smarttubetv/.../DownloadItem.java`, `DownloadOptions.java`, `DownloadJob.java`: deferred format resolution (`targetMaxHeight`) so each queued video resolves fresh URLs right when its turn comes
