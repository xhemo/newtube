package com.newtube.mobile.downloads;

import android.content.ContentResolver;
import android.content.Context;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import androidx.annotation.Nullable;

import com.liskovsoft.sharedutils.helpers.FileHelpers;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * ZNIPETUBE: Where finished downloads live, and how they are opened, shared and deleted.
 *
 * <p>Stored in app-private storage ({@code Android/data/<package>/files/downloads} with a
 * {@code .nomedia} marker, falling back to internal {@code files/downloads_media}) instead of the
 * public MediaStore collections. That keeps downloaded videos out of the phone's Gallery app,
 * requires no storage permissions on any Android version, and works uniformly with {@link MediaMuxer}.
 */
final class DownloadStorage {
    private static final String PRIVATE_EXT_DIR = "downloads";
    private static final String PRIVATE_INT_DIR = "downloads_media";
    private static final String NOMEDIA_FILE = ".nomedia";

    /** An output the muxer can write to, plus what is needed to finish or abandon it. */
    static final class Target {
        final Uri uri;
        @Nullable final File file;
        @Nullable final ParcelFileDescriptor pfd;

        Target(Uri uri, @Nullable File file, @Nullable ParcelFileDescriptor pfd) {
            this.uri = uri;
            this.file = file;
            this.pfd = pfd;
        }
    }

    private final Context mContext;

    DownloadStorage(Context context) {
        mContext = context.getApplicationContext();
    }

    Target create(String fileName, boolean audioOnly) throws IOException {
        File dir = privateMediaDir();
        if (dir == null) {
            throw new IOException("no private download directory available");
        }
        File file = uniqueFile(dir, fileName);
        return new Target(Uri.fromFile(file), file, null);
    }

    MediaMuxer openMuxer(Target target) throws IOException {
        if (target.file == null) {
            throw new IOException("no output path");
        }
        return new MediaMuxer(target.file.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    /** Finalizes the file without publishing it to MediaStore/Gallery. */
    void commit(Target target) throws IOException {
        if (target.pfd != null) {
            target.pfd.close();
        }
    }

    /** Drops a half-written output. */
    void abandon(Target target) {
        try {
            if (target.pfd != null) {
                target.pfd.close();
            }
        } catch (IOException ignored) {
        }
        delete(target.uri.toString());
    }

    boolean delete(@Nullable String uriString) {
        if (uriString == null) {
            return false;
        }
        Uri uri = Uri.parse(uriString);
        try {
            if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
                return mContext.getContentResolver().delete(uri, null, null) > 0;
            }
            if (ContentResolver.SCHEME_FILE.equals(uri.getScheme()) && uri.getPath() != null) {
                File file = new File(uri.getPath());
                return file.delete();
            }
        } catch (SecurityException | IllegalArgumentException e) {
            return false;
        }
        return false;
    }

    /** True when the finished file can still be opened. */
    boolean exists(@Nullable String uriString) {
        if (uriString == null) {
            return false;
        }
        Uri uri = Uri.parse(uriString);
        if (ContentResolver.SCHEME_FILE.equals(uri.getScheme())) {
            return uri.getPath() != null && new File(uri.getPath()).exists();
        }
        try (ParcelFileDescriptor pfd = mContext.getContentResolver().openFileDescriptor(uri, "r")) {
            return pfd != null;
        } catch (FileNotFoundException | SecurityException | IllegalArgumentException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    /** Size of the finished file in bytes, or -1. */
    long sizeOf(@Nullable String uriString) {
        if (uriString == null) {
            return -1;
        }
        Uri uri = Uri.parse(uriString);
        if (ContentResolver.SCHEME_FILE.equals(uri.getScheme())) {
            return uri.getPath() != null ? new File(uri.getPath()).length() : -1;
        }
        try (ParcelFileDescriptor pfd = mContext.getContentResolver().openFileDescriptor(uri, "r")) {
            return pfd != null ? pfd.getStatSize() : -1;
        } catch (IOException | SecurityException | IllegalArgumentException e) {
            return -1;
        }
    }

    /** A URI other apps may read (share sheet) via our downloads FileProvider. */
    @Nullable
    Uri shareUri(@Nullable String uriString) {
        if (uriString == null) {
            return null;
        }
        Uri uri = Uri.parse(uriString);
        if (ContentResolver.SCHEME_FILE.equals(uri.getScheme()) && uri.getPath() != null) {
            File file = new File(uri.getPath());
            try {
                return DownloadsFileProvider.getUriForFile(mContext, mContext.getPackageName() + ".downloads_provider", file);
            } catch (IllegalArgumentException e) {
                return FileHelpers.getFileUri(mContext, uri.getPath());
            }
        }
        return uri;
    }

    @Nullable
    File statsDir() {
        return privateMediaDir();
    }

    @Nullable
    private File privateMediaDir() {
        File dir = mContext.getExternalFilesDir(PRIVATE_EXT_DIR);
        if (dir == null) {
            dir = new File(mContext.getFilesDir(), PRIVATE_INT_DIR);
        }
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        ensureNomedia(dir);
        return dir.isDirectory() ? dir : null;
    }

    private static void ensureNomedia(File dir) {
        File nomedia = new File(dir, NOMEDIA_FILE);
        if (!nomedia.exists()) {
            try {
                //noinspection ResultOfMethodCallIgnored
                nomedia.createNewFile();
            } catch (IOException ignored) {
            }
        }
    }

    private static File uniqueFile(File dir, String fileName) {
        File file = new File(dir, fileName);
        if (!file.exists()) {
            return file;
        }
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            File candidate = new File(dir, base + " (" + i + ")" + ext);
            if (!candidate.exists()) {
                return candidate;
            }
        }
        return new File(dir, base + " " + System.currentTimeMillis() + ext);
    }
}
