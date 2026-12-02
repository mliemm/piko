/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.drawer;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.lang.ref.WeakReference;
import java.util.List;

import app.morphe.extension.instagram.constants.UI;
import app.morphe.extension.instagram.settings.preference.fragments.FragmentHook;
import app.morphe.extension.instagram.utils.IgStr;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceUtils;

/**
 * Adds a Piko settings row to the profile slideout menu.
 *
 * <p>The menu is a vertical list that sits off screen to the left while it is closed, so the list
 * is found by its position rather than by a class name: Instagram's menu classes are obfuscated and
 * the list is not a DrawerLayout. The adapter is wrapped, which leaves the menu's own rows and
 * click handling untouched.
 */
public final class DrawerSettingsRow {

    private static final int MIN_ITEMS = 5;
    private static final int MAX_ITEMS = 60;
    private static final int ROW_TYPE = 0x50494B4F;

    private static WeakReference<Activity> installedActivity = new WeakReference<>(null);

    private DrawerSettingsRow() {
    }

    public static void install(Context context) {
        try {
            Activity activity = activityOf(context);
            if (activity == null) {
                return;
            }
            if (installedActivity.get() == activity) {
                return;
            }
            installedActivity = new WeakReference<>(activity);

            View decor = activity.getWindow().getDecorView();
            decor.getViewTreeObserver().addOnGlobalLayoutListener(
                    new ViewTreeObserver.OnGlobalLayoutListener() {
                        @Override
                        public void onGlobalLayout() {
                            try {
                                RecyclerView list = findMenuList(decor);
                                if (list != null) {
                                    wrap(list);
                                }
                            } catch (Throwable t) {
                                Logger.printException(() -> "DrawerSettingsRow layout failure", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            Logger.printException(() -> "DrawerSettingsRow install failure", t);
        }
    }

    private static Activity activityOf(Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) {
                return (Activity) current;
            }
            current = ((ContextWrapper) current).getBaseContext();
        }
        return current instanceof Activity ? (Activity) current : null;
    }

    private static RecyclerView findMenuList(View root) {
        RecyclerView offScreen = null;
        RecyclerView onScreen = null;
        if (root instanceof RecyclerView) {
            RecyclerView list = (RecyclerView) root;
            if (isMenuList(list)) {
                if (isOffScreen(list)) {
                    offScreen = list;
                } else if (onScreen == null) {
                    onScreen = list;
                }
            }
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                RecyclerView found = findMenuList(group.getChildAt(i));
                if (found != null) {
                    if (isOffScreen(found)) {
                        return found;
                    }
                    if (onScreen == null) {
                        onScreen = found;
                    }
                }
            }
        }
        return offScreen != null ? offScreen : onScreen;
    }

    private static boolean isMenuList(RecyclerView list) {
        RecyclerView.Adapter<?> adapter = list.getAdapter();
        if (adapter == null || adapter instanceof RowAdapter) {
            return false;
        }
        RecyclerView.LayoutManager manager = list.getLayoutManager();
        if (!(manager instanceof LinearLayoutManager)) {
            return false;
        }
        if (((LinearLayoutManager) manager).getOrientation() != LinearLayoutManager.VERTICAL) {
            return false;
        }
        int count = adapter.getItemCount();
        return count >= MIN_ITEMS && count <= MAX_ITEMS;
    }

    private static boolean isOffScreen(RecyclerView list) {
        int[] location = new int[2];
        list.getLocationOnScreen(location);
        return location[0] < 0;
    }

    @SuppressWarnings("unchecked")
    private static void wrap(RecyclerView list) {
        RecyclerView.Adapter<?> adapter = list.getAdapter();
        if (adapter == null || adapter instanceof RowAdapter) {
            return;
        }
        list.setAdapter(new RowAdapter((RecyclerView.Adapter<RecyclerView.ViewHolder>) adapter));
    }

    private static View createRow(ViewGroup parent) {
        Context context = parent.getContext();
        int padding = dp(context, 16);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(padding, padding, padding, padding);
        row.setLayoutParams(new RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setBackgroundResource(selectableItemBackground(context));

        ImageView icon = new ImageView(context);
        Drawable drawable = ResourceUtils.getDrawable(UI.DRAWABLE_GEAR_ICON);
        if (drawable != null) {
            icon.setImageDrawable(drawable);
            icon.setColorFilter(new PorterDuffColorFilter(
                    UI.getThemedColour("igds_color_primary_icon"),
                    PorterDuff.Mode.SRC_ATOP));
        }
        row.addView(icon, new LinearLayout.LayoutParams(dp(context, 24), dp(context, 24)));

        TextView text = new TextView(context);
        text.setText(IgStr.str("piko_title_settings"));
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        text.setTextColor(UI.getThemedColour("igds_color_primary_text"));
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = dp(context, 16);
        row.addView(text, textParams);

        row.setOnClickListener(view -> FragmentHook.startSettings());
        return row;
    }

    private static int selectableItemBackground(Context context) {
        TypedValue value = new TypedValue();
        context.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackground, value, true);
        return value.resourceId;
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                context.getResources().getDisplayMetrics()));
    }

    private static final class RowHolder extends RecyclerView.ViewHolder {
        RowHolder(View itemView) {
            super(itemView);
        }
    }

    private static final class RowAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final RecyclerView.Adapter<RecyclerView.ViewHolder> delegate;

        RowAdapter(RecyclerView.Adapter<RecyclerView.ViewHolder> delegate) {
            this.delegate = delegate;
            setHasStableIds(delegate.hasStableIds());
        }

        @Override
        public int getItemCount() {
            return delegate.getItemCount() + 1;
        }

        @Override
        public int getItemViewType(int position) {
            return position == delegate.getItemCount()
                    ? ROW_TYPE
                    : delegate.getItemViewType(position);
        }

        @Override
        public long getItemId(int position) {
            return position == delegate.getItemCount()
                    ? Long.MIN_VALUE
                    : delegate.getItemId(position);
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            if (viewType == ROW_TYPE) {
                return new RowHolder(createRow(parent));
            }
            return delegate.onCreateViewHolder(parent, viewType);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            if (holder instanceof RowHolder) {
                return;
            }
            delegate.onBindViewHolder(holder, position);
        }

        @Override
        public void onBindViewHolder(
                RecyclerView.ViewHolder holder,
                int position,
                List<Object> payloads
        ) {
            if (holder instanceof RowHolder) {
                return;
            }
            delegate.onBindViewHolder(holder, position, payloads);
        }

        @Override
        public void onViewRecycled(RecyclerView.ViewHolder holder) {
            if (holder instanceof RowHolder) {
                return;
            }
            delegate.onViewRecycled(holder);
        }

        @Override
        public void onAttachedToRecyclerView(RecyclerView recyclerView) {
            delegate.onAttachedToRecyclerView(recyclerView);
        }

        @Override
        public void onDetachedFromRecyclerView(RecyclerView recyclerView) {
            delegate.onDetachedFromRecyclerView(recyclerView);
        }
    }
}
