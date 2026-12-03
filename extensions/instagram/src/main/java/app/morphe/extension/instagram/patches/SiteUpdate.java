/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

import app.morphe.extension.crimera.sharedPreference.SharedPref;
import app.morphe.extension.instagram.settings.Settings;
import app.morphe.extension.instagram.utils.IgStr;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;

/**
 * Tells the reader when a newer build of this app is on patch.mliem.com, and installs it from there.
 *
 * <p>A patched Instagram gets no update prompt of its own, so a new build reached nobody who didn't
 * go looking. With {@link Settings#CHECK_FOR_UPDATES} on, the first opening of the main feed asks
 * our own site at most once a day, on a worker. A newer build shows a card with Update, which
 * downloads it and installs it in place, and Dismiss, which keeps that build's card away for good.
 *
 * <p>The site is behind a password, so the request carries the token the worker holds for this app
 * in {@code UPDATE_TOKENS}. The token is in the app, so it is not a secret from anyone who has the
 * app; it scopes the route to this app and can be rotated to stop the copies already out there.
 *
 * <p>The request is one GET over HTTPS, with no redirect followed, no cookie, short timeouts, a cap
 * on the answer and a User-Agent naming Piko. Only the version, its code, the digest and the
 * address are read from the answer, and the address is checked to be on our own host before
 * anything is downloaded.
 */
@SuppressWarnings("unused")
public final class SiteUpdate {
    static final String LATEST = "https://patch.mliem.com/u/insta/latest.json";
    /** The host a download may come from. The answer's address is checked against it. */
    static final String HOST = "patch.mliem.com";
    /**
     * The token the worker holds for this app in UPDATE_TOKENS. The source carries a placeholder and
     * the private build puts the token in, so a build made from this source has none and never asks.
     */
    static final String TOKEN = "@UPDATE_TOKEN@";
    static final String TOKEN_HEADER = "X-Update-Token";
    static final String ACTION_INSTALL_RESULT = "app.morphe.extension.instagram.UPDATE_INSTALLED";
    static final long INTERVAL_MS = TimeUnit.DAYS.toMillis(1);
    static final int TIMEOUT_MS = 15_000;
    /** The answer is a few hundred bytes. Nothing past this is read. */
    static final int MAX_BODY_BYTES = 64 * 1024;

    /** What the worker answers: the newest build, and where to get it. */
    static final class Latest {
        final String version;
        final long versionCode;
        final String url;
        final String sha256;
        final long size;
        /** The worker's name for this build, which Dismiss remembers. */
        final String key;
        /** When the build was made, in milliseconds, or -1 when the answer gave none. */
        final long builtAt;

        Latest(String version, long versionCode, String url, String sha256, long size,
               String key, long builtAt) {
            this.version = version;
            this.versionCode = versionCode;
            this.url = url;
            this.sha256 = sha256;
            this.size = size;
            this.key = key;
            this.builtAt = builtAt;
        }
    }

    /** Asks the site and answers the body. Tests put a fake in. */
    interface Fetcher {
        String fetch(String url, String token) throws IOException;
    }

    /** Wall time in milliseconds. Its own type, since java.util.function needs Android 7. */
    interface Clock {
        long now();
    }

    static volatile Fetcher fetcher = SiteUpdate::fetchLatest;
    static volatile Clock clock = System::currentTimeMillis;

    private SiteUpdate() {
    }

    /** Whether this build carries a token. Without one there is no update server to ask. */
    static boolean tokenSet() {
        return !TOKEN.startsWith("@");
    }

    /**
     * Called when the main feed is created, on the main thread. A switch that's off, or a check
     * in the last day, starts none.
     */
    public static void onOpening(Context context) {
        try {
            if (!tokenSet() || !SharedPref.getBooleanPref(Settings.CHECK_FOR_UPDATES)) return;
            long now = clock.now();
            long last = lastCheckedAt();
            // A clock set back past the last try doesn't hold the check off for days.
            if (last <= now && now - last < INTERVAL_MS) return;
            long installed = installedVersionCode(context);
            long installedAt = installedAt(context);
            if (installed <= 0) return;
            SharedPref.setStringPref("update_checked_at", String.valueOf(now));
            WeakReference<Context> screen = new WeakReference<>(context);
            Thread worker = new Thread(() -> check(screen, installed, installedAt), "piko-update");
            worker.setDaemon(true);
            worker.start();
        } catch (RuntimeException failure) {
            Logger.printException(() -> "Could not start the site update check", failure);
        }
    }

    /**
     * The Check now row: asks the site now, whatever the switch or the daily gap says, and says
     * what it found. A dismissed build shows its card again, since the reader asked.
     */
    public static void checkNow(Context context) {
        try {
            if (!tokenSet()) {
                Utils.showToastLong("This build has no update server set up");
                return;
            }
            long installed = installedVersionCode(context);
            if (installed <= 0) {
                Utils.showToastLong("Could not read this app's version");
                return;
            }
            long installedAt = installedAt(context);
            SharedPref.setStringPref("update_checked_at", String.valueOf(clock.now()));
            Utils.showToastShort("Checking patch.mliem.com");
            WeakReference<Context> screen = new WeakReference<>(context);
            Thread worker = new Thread(() -> checkNow(screen, installed, installedAt), "piko-update");
            worker.setDaemon(true);
            worker.start();
        } catch (RuntimeException failure) {
            Logger.printException(() -> "Could not start the site update check", failure);
        }
    }

    /** On the worker: asks, and tells the reader the result, with the card when a build is newer. */
    static void checkNow(WeakReference<Context> screen, long installed, long installedAt) {
        Latest latest;
        try {
            latest = latestOf(fetcher.fetch(LATEST, TOKEN));
        } catch (IOException | RuntimeException failure) {
            Logger.printInfo(() -> "Site update check failed: " + failure.getClass().getSimpleName());
            Utils.showToastLong("Could not reach patch.mliem.com");
            return;
        }
        if (latest == null) {
            Utils.showToastLong("patch.mliem.com gave an answer this app can't read");
        } else if (!isNewer(latest, installed, installedAt)) {
            Utils.showToastLong("You have the newest build");
        } else {
            new Handler(Looper.getMainLooper()).post(() -> {
                Context context = screen.get();
                if (context != null) show(context, latest, installed);
            });
        }
    }

    static long lastCheckedAt() {
        try {
            return Long.parseLong(SharedPref.getStringPref(Settings.UPDATE_CHECKED_AT).trim());
        } catch (NumberFormatException notANumber) {
            return 0;
        }
    }

    /** When this build was installed or last updated, in milliseconds, or -1 when it can't be read. */
    static long installedAt(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException | RuntimeException failure) {
            return -1;
        }
    }

    /** The installed app's version code, or -1 when it can't be read. */
    static long installedVersionCode(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? info.getLongVersionCode()
                    : info.versionCode;
        } catch (PackageManager.NameNotFoundException | RuntimeException failure) {
            return -1;
        }
    }

    /** On the worker: asks, and posts the card when the answer is a newer build not dismissed. */
    static void check(WeakReference<Context> screen, long installed, long installedAt) {
        Latest latest;
        try {
            latest = latestOf(fetcher.fetch(LATEST, TOKEN));
        } catch (IOException | RuntimeException failure) {
            Logger.printException(() -> "Site update check failed", failure);
            return;
        }
        if (latest == null || !isNewer(latest, installed, installedAt)) return;
        if (latest.key.equals(SharedPref.getStringPref(Settings.UPDATE_DISMISSED))) return;
        new Handler(Looper.getMainLooper()).post(() -> {
            Context context = screen.get();
            if (context != null) show(context, latest, installed);
        });
    }

    /**
     * Whether the answer is a build newer than the one installed. A patched app keeps the version
     * code of the app it was made from, so a build with the same code counts as newer when it was
     * made after this one was installed.
     */
    static boolean isNewer(Latest latest, long installed, long installedAt) {
        if (latest.versionCode != installed) return latest.versionCode > installed;
        return latest.builtAt > 0 && installedAt > 0 && latest.builtAt > installedAt;
    }

    /** The time of a worker timestamp such as 2026-12-01T09:19:51+00:00, or -1. The worker writes UTC. */
    static long timeOf(String stamp) {
        if (stamp == null || stamp.length() < 19) return -1;
        try {
            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("UTC"));
            return format.parse(stamp.substring(0, 19)).getTime();
        } catch (ParseException | RuntimeException failure) {
            return -1;
        }
    }

    /**
     * The answer as a build, or null when it isn't one: a missing or non-numeric version code, an
     * address that isn't on our host, or a digest that isn't a SHA-256.
     */
    static Latest latestOf(String body) {
        if (body == null) return null;
        try {
            JSONObject answer = new JSONObject(body);
            long versionCode = answer.optLong("versionCode", -1);
            String version = answer.optString("version", "").trim();
            String url = answer.optString("url", "").trim();
            String sha256 = answer.optString("sha256", "").trim();
            long size = answer.optLong("size", -1);
            String key = answer.optString("key", "").trim();
            long builtAt = timeOf(answer.optString("builtAt", ""));
            if (versionCode <= 0 || version.isEmpty() || key.isEmpty()) return null;
            if (!sha256.matches("[0-9a-fA-F]{64}")) return null;
            if (!onOurHost(url)) return null;
            return new Latest(version, versionCode, url, sha256, size, key, builtAt);
        } catch (JSONException failure) {
            return null;
        }
    }

    /** Whether {@code url} is https on {@link #HOST}, so a tampered answer can't point elsewhere. */
    static boolean onOurHost(String url) {
        if (url == null) return false;
        try {
            URL parsed = new URL(url);
            return "https".equals(parsed.getProtocol()) && HOST.equals(parsed.getHost());
        } catch (IOException notAUrl) {
            return false;
        }
    }

    static void show(Context context, Latest latest, long installed) {
        try {
            if (!(context instanceof Activity)) return;
            Activity activity = (Activity) context;
            if (activity.isFinishing() || activity.isDestroyed()) return;
            AlertDialog dialog = new AlertDialog.Builder(activity)
                    .setTitle("Piko " + latest.version + " is out")
                    .setMessage("You have " + installedName(context, installed) + ". " + latest.version
                            + sizeOf(latest) + " is on patch.mliem.com.\n\n"
                            + "Update downloads it and installs it over this app.")
                    .setPositiveButton(IgStr.str("piko_update"), (ignored, which) ->
                            startInstall(activity, latest))
                    .setNegativeButton(IgStr.str("piko_dismiss"), (ignored, which) ->
                            SharedPref.setStringPref("update_dismissed", latest.key))
                    .create();
            dialog.show();
        } catch (RuntimeException failure) {
            Logger.printException(() -> "Could not show the site update card", failure);
        }
    }

    /** The build's size for the card, or nothing when the answer gave none. */
    static String sizeOf(Latest latest) {
        return latest.size > 0 ? " (" + megabytes(latest.size) + ")" : "";
    }

    /** The installed version name, or the build number when it can't be read. */
    static String installedName(Context context, long installed) {
        try {
            String name = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0).versionName;
            return name == null || name.isEmpty() ? "build " + installed : name;
        } catch (PackageManager.NameNotFoundException | RuntimeException failure) {
            return "build " + installed;
        }
    }

    static String megabytes(long bytes) {
        return String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0));
    }

    /** Guards against a second tap opening a second session while one is running. */
    private static volatile boolean installing;

    /**
     * Shows the download card and runs the install on a worker. The card stays up until the session
     * is committed or the attempt fails, so a tap always answers with something.
     */
    static void startInstall(Activity activity, Latest latest) {
        if (installing) return;
        installing = true;
        ProgressCard card = new ProgressCard(activity, latest);
        card.show();
        Thread worker = new Thread(() -> {
            String failure = null;
            try {
                failure = install(activity, latest, card);
            } catch (RuntimeException unexpected) {
                Logger.printException(() -> "Could not install the update", unexpected);
                failure = "Could not install the update";
            } finally {
                installing = false;
                card.dismiss();
            }
            if (failure != null) {
                String message = failure;
                new Handler(Looper.getMainLooper()).post(() -> Utils.showToastLong(message));
            }
        }, "piko-update-install");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * The card shown while the build downloads. Its bar is updated from the worker, and only when
     * the whole percent changes, so a 160 MB download doesn't post thousands of updates.
     */
    static final class ProgressCard {
        private final AlertDialog dialog;
        private final ProgressBar bar;
        private final TextView status;
        private final long total;
        /** Below every real percent, so the first update always posts, including an unknown size. */
        private volatile int lastPercent = Integer.MIN_VALUE;

        ProgressCard(Activity activity, Latest latest) {
            total = latest.size;
            LinearLayout body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            int padding = dp(activity, 24);
            body.setPadding(padding, padding, padding, 0);

            status = new TextView(activity);
            status.setText("Starting the download");
            body.addView(status);

            bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setIndeterminate(total <= 0);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.topMargin = dp(activity, 16);
            body.addView(bar, params);

            dialog = new AlertDialog.Builder(activity)
                    .setTitle("Updating to " + latest.version)
                    .setView(body)
                    .setCancelable(false)
                    .create();
        }

        void show() {
            try {
                dialog.show();
            } catch (RuntimeException failure) {
                Logger.printException(() -> "Could not show the download card", failure);
            }
        }

        void dismiss() {
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    dialog.dismiss();
                } catch (RuntimeException gone) {
                    // The screen went away with the card.
                }
            });
        }

        /** Called on the worker with the bytes written so far. */
        void progress(long written) {
            int percent = total > 0 ? (int) Math.min(100, written * 100 / total) : -1;
            if (percent == lastPercent) return;
            lastPercent = percent;
            String text = percent >= 0
                    ? percent + "% of " + megabytes(total)
                    : megabytes(written) + " downloaded";
            new Handler(Looper.getMainLooper()).post(() -> {
                if (percent >= 0) bar.setProgress(percent);
                status.setText(text);
            });
        }
    }

    static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }

    /**
     * Downloads the build and hands it to Android's installer, on a worker. The bytes go straight
     * into a {@link PackageInstaller} session, so nothing is written to storage and no content
     * provider is needed. The digest the worker published is checked as the bytes arrive, and a
     * session that doesn't match is abandoned before it can be committed.
     *
     * <p>Android answers a commit from an app that isn't the installer of record with "pending user
     * action" and an intent for its own confirmation screen, and shows nothing until the app starts
     * that intent. So a receiver listens for the answer while the install runs, starts the screen,
     * and goes away on any other answer.
     *
     * <p>Answers null when the session was committed, or what went wrong for the reader.
     */
    static String install(Activity activity, Latest latest, ProgressCard card) {
        Context context = activity.getApplicationContext();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && !context.getPackageManager().canRequestPackageInstalls()) {
                new Handler(Looper.getMainLooper()).post(() -> askForPermission(activity));
                return null;
            }
            PackageInstaller installer = context.getPackageManager().getPackageInstaller();
            BroadcastReceiver listener = null;
            boolean committed = false;
            PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            if (latest.size > 0) params.setSize(latest.size);
            int id = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(id)) {
                String digest;
                try (OutputStream out = session.openWrite("piko.apk", 0, latest.size)) {
                    digest = download(latest.url, out, card);
                    if (!digest.equalsIgnoreCase(latest.sha256)) {
                        session.abandon();
                        return "The download did not match the published digest";
                    }
                    session.fsync(out);
                }
                listener = listen(context);
                session.commit(result(context).getIntentSender());
                committed = true;
            } finally {
                if (!committed && listener != null) stopListening(context, listener);
            }
            return null;
        } catch (IOException | RuntimeException failure) {
            Logger.printException(() -> "Could not install the update", failure);
            return "Could not download the update";
        }
    }

    /**
     * The installer's answer goes to this app and nowhere else. The intent is mutable because the
     * system adds the status and the confirmation intent to it, which an immutable one can't take.
     */
    private static PendingIntent result(Context context) {
        Intent intent = new Intent(ACTION_INSTALL_RESULT).setPackage(context.getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
        return PendingIntent.getBroadcast(context, 0, intent, flags);
    }

    /** Listens for the installer's answer: starts its confirmation screen, and stops on any other answer. */
    static BroadcastReceiver listen(Context context) {
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context received, Intent answer) {
                int status = answer.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = confirmation(answer);
                    if (confirm == null) return;
                    try {
                        received.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (ActivityNotFoundException | SecurityException failure) {
                        Logger.printException(() -> "Could not open the install confirmation", failure);
                    }
                    return;
                }
                stopListening(context, this);
                if (status != PackageInstaller.STATUS_SUCCESS) {
                    Logger.printInfo(() -> "The update was not installed, status " + status);
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_INSTALL_RESULT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
        return receiver;
    }

    static void stopListening(Context context, BroadcastReceiver receiver) {
        try {
            context.unregisterReceiver(receiver);
        } catch (IllegalArgumentException alreadyGone) {
            // The receiver was already removed by an earlier answer.
        }
    }

    /** The screen the installer wants shown, or null when the answer carries none. */
    @SuppressWarnings("deprecation")
    static Intent confirmation(Intent answer) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? answer.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                : answer.getParcelableExtra(Intent.EXTRA_INTENT);
    }

    /** Sends the reader to the "install unknown apps" switch for this app. */
    static void askForPermission(Activity activity) {
        try {
            activity.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())));
        } catch (ActivityNotFoundException | SecurityException failure) {
            Logger.printException(() -> "Could not open the install permission", failure);
        }
    }

    /** Copies the answer into {@code out} and answers its SHA-256 in lower case hex. */
    static String download(String url, OutputStream out, ProgressCard card) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty(TOKEN_HEADER, TOKEN);
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("The download answered " + code);
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            long written = 0;
            try (InputStream in = connection.getInputStream()) {
                byte[] buffer = new byte[64 * 1024];
                for (int read; (read = in.read(buffer)) != -1; ) {
                    sha256.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                    written += read;
                    card.progress(written);
                }
            }
            return hex(sha256.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 is not available", impossible);
        } finally {
            connection.disconnect();
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) text.append(String.format("%02x", value));
        return text.toString();
    }

    static String fetchLatest(String url, String token) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty(TOKEN_HEADER, token);
            connection.setRequestProperty("User-Agent", "Piko");
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("The site answered " + code);
            try (InputStream in = connection.getInputStream()) {
                return readCapped(in, MAX_BODY_BYTES);
            }
        } finally {
            connection.disconnect();
        }
    }

    static String readCapped(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int read; (read = in.read(buffer)) != -1; ) {
            if (out.size() + read > cap) throw new IOException("The answer ran past " + cap + " bytes");
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static void resetForTests() {
        fetcher = SiteUpdate::fetchLatest;
        clock = System::currentTimeMillis;
    }
}
