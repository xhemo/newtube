package com.newtube.mobile.downloads;

import androidx.core.content.FileProvider;

/**
 * ZNIPETUBE: Dedicated FileProvider subclass for sharing app-private downloaded files without
 * colliding with {@code appupdatechecker2}'s {@link FileProvider} manifest entry.
 */
public final class DownloadsFileProvider extends FileProvider {
}
