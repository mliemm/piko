/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.settings.preference.widgets;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import app.morphe.extension.instagram.patches.SiteUpdate;

/** The Check for an update now row, which shows the download's bar while a build downloads. */
public final class UpdatePref extends ButtonPref {
    private static final String TAG_BAR = "piko_update_bar";
    /** The rows on a screen now or before. Weak, so a closed screen can go. Main thread only. */
    private static final Set<UpdatePref> ROWS = Collections.newSetFromMap(new WeakHashMap<>());

    public UpdatePref(Context context) {
        super(context);
    }

    /** Redraws every row from {@link SiteUpdate}'s state. Call it on the main thread. */
    public static void refreshAll() {
        for (UpdatePref row : ROWS) row.notifyChanged();
    }

    @Override
    public CharSequence getSummary() {
        String status = SiteUpdate.downloadStatus();
        return status != null ? status : super.getSummary();
    }

    @Override
    protected View onCreateView(ViewGroup parent) {
        View view = super.onCreateView(parent);
        LinearLayout column = view.findViewWithTag(InstagramPreferenceStyle.TAG_TEXT_COLUMN);
        ProgressBar bar = new ProgressBar(getContext(), null, android.R.attr.progressBarStyleHorizontal);
        bar.setTag(TAG_BAR);
        bar.setMax(100);
        ColorStateList tint = ColorStateList.valueOf(InstagramPreferenceStyle.selectionColor());
        bar.setProgressTintList(tint);
        bar.setIndeterminateTintList(tint);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = InstagramPreferenceStyle.dp(getContext(), 8);
        column.addView(bar, params);
        return view;
    }

    @Override
    protected void onBindView(View view) {
        super.onBindView(view);
        ROWS.add(this);
        boolean downloading = SiteUpdate.downloadStatus() != null;
        int percent = SiteUpdate.downloadPercent();
        InstagramPreferenceStyle.setTrailingVisible(view, !downloading);
        ProgressBar bar = view.findViewWithTag(TAG_BAR);
        bar.setVisibility(downloading ? View.VISIBLE : View.GONE);
        bar.setIndeterminate(percent < 0);
        if (percent >= 0) bar.setProgress(percent);
    }
}
