/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.settings.preference;

import android.content.Context;
import android.preference.Preference;
import android.util.AttributeSet;

import app.morphe.extension.youtube.downloads.DownloadManagerSheet;

/**
 * Opens the in-app Download Manager sheet directly from Morphe Downloads settings.
 */
@SuppressWarnings({"unused", "deprecation"})
public class OpenDownloadsManagerPreference extends Preference {

    {
        setOnPreferenceClickListener(pref -> {
            DownloadManagerSheet.show(getContext());
            return true;
        });
    }

    public OpenDownloadsManagerPreference(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
    }

    public OpenDownloadsManagerPreference(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public OpenDownloadsManagerPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public OpenDownloadsManagerPreference(Context context) {
        super(context);
    }
}
