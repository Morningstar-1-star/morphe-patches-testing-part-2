/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.settings.preference;

import android.content.Context;
import android.preference.Preference;
import android.util.AttributeSet;

import app.morphe.extension.youtube.patches.notifications.CommentRepliesSheet;

/**
 * Opens the in-app My Comments &amp; Replies sheet directly from Morphe settings.
 */
@SuppressWarnings({"unused", "deprecation"})
public class SavedCommentRepliesPreference extends Preference {

    {
        setOnPreferenceClickListener(pref -> {
            CommentRepliesSheet.show(getContext());
            return true;
        });
    }

    public SavedCommentRepliesPreference(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
    }

    public SavedCommentRepliesPreference(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public SavedCommentRepliesPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public SavedCommentRepliesPreference(Context context) {
        super(context);
    }
}
