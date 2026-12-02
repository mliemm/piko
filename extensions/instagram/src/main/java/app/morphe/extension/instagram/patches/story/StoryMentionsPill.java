/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.story;

import static app.morphe.extension.instagram.utils.IgStr.str;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;
import android.widget.TextView;

import java.util.Set;
import java.util.TreeSet;

import app.morphe.extension.crimera.PikoUtils;
import app.morphe.extension.instagram.entity.MediaData;
import app.morphe.extension.instagram.entity.UserData;
import app.morphe.extension.instagram.utils.Pref;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;

/** A button to the right of the story username that drops down the accounts tagged in the story on screen. */
public class StoryMentionsPill {
    private static final String TAG = "piko_story_mentions_pill";
    /** How many frames the placement waits for the username and the pill's own measure. */
    private static final int PLACE_TRIES = 8;

    public static void onStoryShown(Object fragment, View root, Object media) {
        try {
            if (!(root instanceof ViewGroup)) return;
            ViewGroup host = (ViewGroup) root;
            View previous = host.findViewWithTag(TAG);
            if (previous != null) host.removeView(previous);
            if (media == null || !Pref.storyMentionsPill()) return;

            MediaData story = new MediaData(media);
            Set<UserData> mentions = story.getMentionSet();
            if (mentions == null) return;
            Set<String> names = new TreeSet<>();
            for (UserData user : mentions) names.add(user.getUsername());
            if (names.isEmpty()) return;

            Context context = host.getContext();
            float dp = context.getResources().getDisplayMetrics().density;
            TextView pill = new TextView(context);
            pill.setTag(TAG);
            pill.setText("@ " + names.size() + " " + str("piko_story_mentions_pill_label") + " ▾");
            pill.setTextColor(Color.WHITE);
            pill.setTextSize(13);
            pill.setPadding((int) (12 * dp), (int) (6 * dp), (int) (12 * dp), (int) (6 * dp));
            GradientDrawable background = new GradientDrawable();
            background.setColor(0x99000000);
            background.setCornerRadius(16 * dp);
            pill.setBackground(background);
            pill.setElevation(8 * dp);
            pill.setOnClickListener(v -> showNames(fragment, pill, names));
            host.addView(pill, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            // setX and setY place the button the same way whatever layout the story view uses.
            final String[] owners = ownersOf(story);
            host.post(() -> placeRightOfUsername(host, pill, owners, dp, PLACE_TRIES));
        } catch (Exception ex) {
            Logger.printException(() -> "Failed to show tagged accounts", ex);
        }
    }

    /** The story owner as the header can spell it: the username, and the full name when it differs. */
    private static String[] ownersOf(MediaData story) {
        try {
            UserData user = story.getUserData();
            String username = user.getUsername();
            if (username == null || username.trim().isEmpty()) return new String[0];
            String fullName = user.getFullName();
            if (fullName != null && !fullName.trim().isEmpty() && !fullName.equals(username)) {
                return new String[] {username, fullName.trim()};
            }
            return new String[] {username};
        } catch (Exception ignored) {
            return new String[0];
        }
    }

    private static float belowHeader(ViewGroup host, float dp) {
        int id = ResourceUtils.getIdentifier(ResourceType.ID, "reel_viewer_header_container");
        View header = id == 0 ? null : host.findViewById(id);
        if (header == null || header.getHeight() == 0) return 96 * dp;
        int[] headerAt = new int[2];
        int[] hostAt = new int[2];
        header.getLocationInWindow(headerAt);
        host.getLocationInWindow(hostAt);
        return headerAt[1] - hostAt[1] + header.getHeight() + 4 * dp;
    }

    /**
     * Puts the pill beside the username. The username lands on screen a frame or two after the
     * story is bound, and the pill needs one pass before its own height is known, so the first
     * frames retry instead of settling for the fallback spot under the header.
     */
    private static void placeRightOfUsername(ViewGroup host, View pill, String[] owners, float dp, int tries) {
        // Another story took over and removed this pill, so its placement stops.
        if (pill.getParent() != host) return;
        View username = findUsername(host, owners);
        if ((username == null || pill.getHeight() == 0) && tries > 1) {
            host.post(() -> placeRightOfUsername(host, pill, owners, dp, tries - 1));
            return;
        }
        if (username == null) {
            pill.setX(12 * dp);
            pill.setY(belowHeader(host, dp));
            return;
        }
        int[] at = new int[2];
        int[] hostAt = new int[2];
        username.getLocationInWindow(at);
        host.getLocationInWindow(hostAt);
        int width = Math.max(username.getWidth(), username.getMeasuredWidth());
        pill.setX(at[0] - hostAt[0] + width + 6 * dp);
        pill.setY(at[1] - hostAt[1] + (username.getHeight() - pill.getHeight()) / 2f);
    }

    /**
     * The username in the story header, spelled the way the header spells the owner. The header
     * container is looked up first because a text match anywhere else could be another view, but
     * when the build has no such id, or the username is not inside it, the whole story view is
     * searched: the header is part of the fragment's own tree, however deep the build nests it.
     */
    private static View findUsername(ViewGroup host, String[] owners) {
        if (owners.length == 0) return null;
        int id = ResourceUtils.getIdentifier(ResourceType.ID, "reel_viewer_header_container");
        View header = id == 0 ? null : host.findViewById(id);
        if (header instanceof ViewGroup) {
            View found = findUsername((ViewGroup) header, owners, 0);
            if (found != null) return found;
        }
        return findUsername(host, owners, 0);
    }

    private static View findUsername(ViewGroup group, String[] owners, int depth) {
        if (depth > 24) return null;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView) {
                CharSequence text = ((TextView) child).getText();
                String value = text == null ? "" : text.toString().trim();
                if (!value.isEmpty()) {
                    for (String owner : owners) {
                        if (value.startsWith(owner)) return child;
                    }
                }
            }
            if (child instanceof ViewGroup) {
                View found = findUsername((ViewGroup) child, owners, depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void showNames(Object fragment, View pill, Set<String> names) {
        try {
            PopupMenu menu = new PopupMenu(pill.getContext(), pill);
            for (String name : names) menu.getMenu().add("@" + name);
            boolean[] picked = {false};
            menu.setOnMenuItemClickListener(item -> {
                picked[0] = true;
                String name = item.getTitle().toString().substring(1);
                PikoUtils.openUrl("instagram://user?username=" + name, true);
                return true;
            });
            // After a name is picked the story stays paused behind the profile.
            menu.setOnDismissListener(dismissed -> {
                if (!picked[0]) resume(fragment);
            });
            pause(fragment);
            menu.show();
        } catch (Exception ex) {
            Logger.printException(() -> "Failed to list tagged accounts", ex);
        }
    }

    private static void pause(Object fragment) {
        try {
            pauseStory(fragment, "context_switch");
        } catch (Exception ex) {
            Logger.printException(() -> "Failed to pause the story", ex);
        }
    }

    private static void resume(Object fragment) {
        try {
            resumeStory(fragment, "resume");
        } catch (Exception ex) {
            Logger.printException(() -> "Failed to resume the story", ex);
        }
    }

    // The patch injects calls to the native methods resolved from the target apk.
    private static void pauseStory(Object fragment, String reason) {}

    private static void resumeStory(Object fragment, String reason) {}
}
