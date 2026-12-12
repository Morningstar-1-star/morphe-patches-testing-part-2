/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import android.app.Activity;
import android.content.Intent;

import androidx.annotation.Nullable;

import java.util.function.Consumer;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;

/**
 * Decouples foreground download notifications (in {@code shared-youtube}) from opening
 * YouTube's {@code DownloadManagerSheet} on an active {@link Activity}.
 */
public final class DownloadManagerLauncher {

    public static final String EXTRA_OPEN_DOWNLOADS = "morphe_open_downloads_manager";

    @Nullable
    private static volatile Consumer<Activity> openManagerHandler;

    private DownloadManagerLauncher() {
    }

    public static void setOpenManagerHandler(@Nullable Consumer<Activity> handler) {
        openManagerHandler = handler;
    }

    /**
     * Checks whether {@code activity} was launched/resumed with {@link #EXTRA_OPEN_DOWNLOADS}
     * and opens the in-app Download Manager if a handler is registered.
     */
    public static void consumeIntent(@Nullable Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        try {
            Intent intent = activity.getIntent();
            if (intent == null || !intent.getBooleanExtra(EXTRA_OPEN_DOWNLOADS, false)) {
                return;
            }
            intent.removeExtra(EXTRA_OPEN_DOWNLOADS);
            Consumer<Activity> handler = openManagerHandler;
            if (handler != null) {
                Utils.runOnMainThreadNowOrLater(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        handler.accept(activity);
                    }
                });
            }
        } catch (Exception ex) {
            Logger.printException(() -> "consumeIntent failure", ex);
        }
    }
}
