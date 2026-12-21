// SPDX-License-Identifier: Apache-2.0
package liveactivities.ks;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import android.os.Handler;
import android.os.Looper;
import me.jxl.kiosk.plugins.KioskPlugin;
import me.jxl.kiosk.plugins.OverlaySpec;
import me.jxl.kiosk.plugins.PluginHost;

/**
 * Shows Home Assistant activities as native cards over the screensaver. Each kiosk follows the entities its activities
 * read through KS's own Home Assistant connection while the screensaver or the preview shows, and lets go of them
 * otherwise. Home Assistant owns the state; the plugin only presents it and sends the actions a person presses.
 *
 * <p>KS runs the callbacks on its plugin worker. Card buttons call press on the main thread, so every entry point
 * holds this object's lock. None of them blocks: host calls only queue their work.
 */
public final class LiveActivitiesPlugin implements KioskPlugin {
    static final String OVERLAY = "activities";
    static final String SAVER_EVENT = "screensaver.state";
    /** Whether the Clock screensaver shows its Night colors, and which. */
    static final String APPEARANCE_EVENT = "screensaver.appearance";
    static final String ENTITY_EVENT = "ha.entity.";
    /** The kiosk's own timers, for a Timers activity. KS 2026.12.11 and later. */
    static final String TIMERS_EVENT = "timers.state";
    static final long SENT_MS = 4_000, FAILED_MS = 12_000;

    private PluginHost host;
    private boolean alive;
    private Settings settings;
    private int saverRevision;
    private int appearanceRevision;
    private boolean awaitingAlarm;
    private boolean alarmActive;
    /** [text, background] while the Clock shows its Night colors, else null. */
    private int[] night;
    /** The appearance hides widgets, blanks the screen or shows Now Playing. */
    private boolean cleared;
    /** Hidden while KS says whether the screensaver still runs, after whatever cleared the cards let go or the view went. */
    private boolean held;
    /** The last appearance had a view, so a null view next means the screensaver is ending or turning Dim. */
    private boolean viewed;
    /** Null until KS answers or sends the first screensaver state. */
    private Boolean saverActive;
    private boolean previewing;
    /** Entities subscribed now. An event for any other is late and ignored. */
    private final Set<String> subscribed = new LinkedHashSet<>();
    private final Map<String, Cards.Entity> heard = new HashMap<>();
    /** Per activity key: at most one action out, and what the last one said. */
    private final Map<String, Cards.Pending> pending = new HashMap<>();
    private final Map<String, Cards.Feedback> feedback = new HashMap<>();
    /** Home Assistant's temperature unit, for climate entities without their own step. Asked once per showing. */
    private String temperatureUnit;
    private boolean unitAsked;
    /** The delays a refresh is queued for, one per delay, so a slow retry never holds back a quick one. */
    private final Set<Long> refreshQueued = new HashSet<>();
    /** Lookups Home Assistant could not answer are asked again later; one wait at a time. */
    private boolean lookupsQueued;
    private String subscribeError;
    /** The timers KS shows, in its order, or null until it says. Only while a Timers activity is followed. */
    private volatile List<Cards.Timer> timers;
    /** Bumped by each timers.state event, start, stop and turning Timers off, so an older read never wins. */
    private volatile int timersRevision;
    private volatile boolean timersWatching;
    /** KS before 2026.12.11 refused the event. Asked again only at the next start. */
    private volatile boolean timersUnsupported;
    /** A busy subscription's retry is queued, so a settings change does not queue another. */
    private volatile boolean timersRetryQueued;
    /** Per card entity, its integration's domain; "" where Home Assistant could not say. For the Integration heading. */
    private final Map<String, String> platforms = new HashMap<>();
    /** Per integration domain, its name, such as LG ThinQ; "" where Home Assistant could not say. */
    private final Map<String, String> integrations = new HashMap<>();
    /** One lookup out at a time. */
    private boolean lookingUp;
    final ActivityOverlay overlay = new ActivityOverlay(this::press);
    private boolean shown;
    private String shownSpec;
    private Cards.Board posted;
    /** Null for the device's clock and current zone. Tests fix the time and the zone. */
    Clock clock;
    /** Runs a task later on the main thread. The tests run it by hand. */
    /** The main thread's, for the tasks below; stop drops what is still queued. */
    private Handler handler;
    Later later = (task, millis) -> {
        if (handler == null) handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(() -> {
            try {
                task.run();
            } catch (RuntimeException sessionEnded) {
                // On the main thread, outside KS's guard: a host revoked just before stop must not end the app.
            }
        }, millis);
    };

    interface Later {
        void run(Runnable task, long millis);
    }

    @Override public synchronized void start(PluginHost host, Map<String, Object> values) {
        this.host = host;
        alive = true;
        settings = Settings.parse(values);
        reset();
        host.subscribe(SAVER_EVENT);
        try {
            host.subscribe("alarm.state");
            awaitingAlarm = true;
        } catch (IllegalArgumentException olderHost) {
            // KS before 2026.11.30 has no alarm events.
        }
        try {
            host.subscribe(APPEARANCE_EVENT);
            final int seen = appearanceRevision;
            host.executeCommand("getScreensaverAppearance", Collections.<String, Object>emptyMap(), (ok, data, error) -> {
                synchronized (this) {
                    if (!alive || seen != appearanceRevision || !ok || !(data instanceof Map)) return;
                    appearance((Map<?, ?>) data);
                }
            });
        } catch (IllegalArgumentException olderHost) {
            // KS 2026.10.39 and older ignore minAppVersion and know no such event: the cards keep their own colors.
        }
        ask(host, saverRevision, 0);
        readAlarm(host, 1);
        watchTimers(host, 1);
        refresh();
    }

    @Override public synchronized void configure(Map<String, Object> values) {
        settings = Settings.parse(values);
        // A removed activity's action may still answer. Its reply finds no pending entry and is dropped. A timer card's
        // key is its row's key, a slash and the timer's ID.
        Set<String> rows = keysOf(settings.followed);
        pending.keySet().removeIf(key -> !rows.contains(row(key)));
        feedback.keySet().removeIf(key -> !rows.contains(row(key)));
        watchTimers(host, 1);
        // Only a different set of entities touches Home Assistant; looks alone just redraw.
        refresh();
    }

    @Override public synchronized void execute(String command, Map<String, Object> arguments) {
        if ("preview".equals(command)) previewing = true;
        else if ("endPreview".equals(command)) previewing = false;
        else throw new IllegalArgumentException("Unknown command " + command);
        refresh();
    }

    @Override public synchronized void onEvent(String event, Map<String, Object> payload) {
        if (event.equals("ks." + SAVER_EVENT)) {
            saverRevision++;
            saverActive = Boolean.TRUE.equals(payload.get("active"));
            held = false;
            refresh();
        } else if (event.equals("ks." + APPEARANCE_EVENT)) {
            appearanceRevision++;
            appearance(payload);
        } else if (event.equals("ks.alarm.state")) {
            alarm(payload.get("phase"));
        } else if (event.equals("ks." + TIMERS_EVENT)) {
            if (!timersWatching) return; // late, after Timers was turned off
            timersRevision++;
            timers(payload);
        } else if (event.startsWith("ks." + ENTITY_EVENT)) {
            String id = event.substring(("ks." + ENTITY_EVENT).length());
            if (!subscribed.contains(id)) return; // a late event for an entity no card reads now
            Cards.Entity entity = Cards.Entity.next(heard.get(id), payload);
            heard.put(id, entity);
            // A temperature the card showed while waiting gives way once the entity has spoken since.
            for (Iterator<Map.Entry<String, Cards.Pending>> it = pending.entrySet().iterator(); it.hasNext();) {
                Map.Entry<String, Cards.Pending> entry = it.next();
                Settings.Activity activity = settings.followed(entry.getKey());
                if (entry.getValue().done && activity != null && activity.entity.equals(id)) it.remove();
            }
            refresh();
        } else if (event.equals("settings.button")) {
            Object id = payload.get("id");
            if (!"showPreview".equals(id) && !"hidePreview".equals(id)) return;
            previewing = "showPreview".equals(id);
            refresh();
            Object run = payload.get("run");
            if (run instanceof String) host.setupResult((String) run, "success", previewing
                ? "Showing every enabled activity, conditions aside. Their buttons control the real devices. Hide preview takes them away."
                : "Preview hidden.");
        }
    }

    @Override public synchronized void stop() {
        // KS revokes the host, its subscriptions and the overlay before calling stop.
        alive = false;
        host = null;
        // No unsubscribe: the host is revoked by now, and KS drops the subscriptions itself.
        reset();
        if (handler != null) handler.removeCallbacksAndMessages(null);
    }

    /**
     * A card button, on the main thread, with the call it was drawn for. Each press sends one call; nothing is ever
     * sent again on its own. A tap held while settings changed what the button calls is dropped, not redirected.
     */
    synchronized void press(String key, String actionId, String target) {
        Cards.Pending waiting = pending.get(key);
        // A tap Android queued before the cards hid, such as for an alarm, must not reach the device.
        if (!alive || host == null || !shown || (waiting != null && !waiting.done)) return;
        if (key.indexOf('/') >= 0) {
            pressTimer(key, actionId, target);
            return;
        }
        Settings.Activity activity = settings.followed(key);
        Cards.Card card = activity == null ? null : card(activity, ZonedDateTime.now(clock()));
        Cards.Action action = card == null ? null : card.action(actionId);
        if (action == null || !action.enabled || !action.target.equals(target)) return;
        Double temperature = null;
        String label = action.label;
        if ("cooler".equals(actionId) || "warmer".equals(actionId)) {
            Cards.Entity source = heard.get(activity.entity);
            // A second step builds on the target still waiting to be reported.
            Double from = waiting != null && waiting.target != null ? waiting.target : Cards.number(source, "temperature");
            temperature = Cards.adjusted(source, from, Cards.step(source, temperatureUnit), "warmer".equals(actionId) ? 1 : -1);
            if (temperature == null) return;
            label = "target " + Cards.temperature(temperature, Cards.step(source, temperatureUnit), Locale.getDefault());
        }
        final Cards.Pending sent = new Cards.Pending(actionId, label, temperature);
        try {
            host.haCall(Cards.call(activity, actionId, temperature), (ok, data, error) -> answered(key, sent, ok, error));
            pending.put(key, sent);
            feedback.remove(key);
        } catch (IllegalStateException busy) {
            // Over KS's shared limits, or the session just ended. Nothing went out, so the person may press again.
            feedback.put(key, new Cards.Feedback("Kiosk Satellite is busy. Try again.", true, clock().instant().plusMillis(FAILED_MS)));
        }
        refresh();
    }

    /** What one session knew, forgotten at stop and start: KS dropped its subscriptions and its calls' answers. */
    private void reset() {
        pending.clear();
        feedback.clear();
        shown = false;
        shownSpec = null;
        posted = null;
        subscribed.clear();
        heard.clear();
        refreshQueued.clear();
        saverActive = null;
        previewing = false;
        timers = null;
        timersWatching = false;
        timersUnsupported = false;
        timersRetryQueued = false;
        timersRevision++;
        lookingUp = false;
        lookupsQueued = false;
        unitAsked = false;
        awaitingAlarm = false; // start sets it again once the alarm event is followed
        alarmActive = false;
        cleared = false;
        held = false;
        viewed = false;
        night = null;
        // Answers to the last session's reads are older than anything this one hears.
        saverRevision++;
        appearanceRevision++;
    }

    /** A timer card's button: one controlTimer for the timer the card was drawn for, if KS still shows it. */
    private void pressTimer(String key, String actionId, String target) {
        Settings.Activity activity = settings.followed(row(key));
        Cards.Timer timer = activity == null ? null : timer(key.substring(key.indexOf('/') + 1));
        if (timer == null) return; // gone since the card was drawn
        Cards.Action action = Cards.timerCard(activity, timer, null, null, ZonedDateTime.now(clock())).action(actionId);
        if (action == null || !action.enabled || !action.target.equals(target)) return;
        Map<String, Object> arguments = new HashMap<>();
        arguments.put("id", timer.id);
        arguments.put("action", Cards.timerCommand(actionId));
        final Cards.Pending sent = new Cards.Pending(actionId, action.label.toLowerCase(Locale.ROOT), null);
        try {
            host.executeCommand("controlTimer", arguments, (ok, data, error) -> answered(key, sent, ok, error));
            pending.put(key, sent);
            feedback.remove(key);
        } catch (IllegalStateException busy) {
            feedback.put(key, new Cards.Feedback("Kiosk Satellite is busy. Try again.", true, clock().instant().plusMillis(FAILED_MS)));
        }
        refresh();
    }

    private Cards.Timer timer(String id) {
        List<Cards.Timer> now = timers;
        if (now != null) for (Cards.Timer timer : now) if (timer.id.equals(id)) return timer;
        return null;
    }

    /** The activity part of a card key: a timer card's is its row's key, a slash and the timer's ID. */
    static String row(String key) {
        int slash = key.indexOf('/');
        return slash < 0 ? key : key.substring(0, slash);
    }

    /**
     * Follows timers.state while a Timers activity is followed, whatever the screensaver does: the event does not restart
     * KS's Home Assistant connection. Only a refused subscription means an older KS; a busy one is tried again.
     */
    private void watchTimers(final PluginHost host, final int delaySeconds) {
        if (!alive || host == null) return;
        if (settings.timers == null) {
            if (timersWatching) {
                try {
                    host.unsubscribe(TIMERS_EVENT);
                } catch (RuntimeException gone) {
                    // Revoked, or never there: nothing to let go of.
                }
            }
            if (timersWatching || timersRetryQueued) {
                timersWatching = false;
                timersRetryQueued = false; // its retry is a no-op now, and turning Timers on again subscribes at once
                timers = null;
                timersRevision++;
            }
            return;
        }
        if (timersWatching || timersUnsupported || timersRetryQueued) return;
        try {
            host.subscribe(TIMERS_EVENT);
        } catch (IllegalArgumentException olderHost) {
            timersUnsupported = true;
            return;
        } catch (IllegalStateException busy) {
            timersRetryQueued = true;
            retryTimers(host, timersRevision, delaySeconds);
            return;
        }
        timersWatching = true;
        timersRevision++; // a retry left from an earlier watch reads nothing
        readTimers(host, 1);
    }

    private synchronized void readTimers(final PluginHost host, final int delaySeconds) {
        if (!alive || !timersWatching) return;
        final int seen = timersRevision;
        try {
            host.executeCommand("getTimers", Collections.<String, Object>emptyMap(), (ok, data, error) -> {
                synchronized (this) {
                    if (!alive || !timersWatching || seen != timersRevision) return; // an event already said more
                    if (ok && data instanceof Map) timers((Map<?, ?>) data);
                    else retryTimers(host, seen, delaySeconds); // a timeout or failure, never a sign of an older KS
                }
            });
        } catch (IllegalStateException busy) {
            retryTimers(host, seen, delaySeconds);
        }
    }

    /** 1, 2, 4 … 30 seconds apart, as for the alarm state. An event, a new watch, Timers off, stop or start since cancel it. */
    private void retryTimers(final PluginHost host, final int revision, final int delaySeconds) {
        later.run(() -> {
            synchronized (this) {
                if (!alive || host != this.host || revision != timersRevision) return;
                if (!timersWatching) {
                    timersRetryQueued = false;
                    watchTimers(host, Math.min(30, delaySeconds * 2));
                    refresh();
                } else {
                    readTimers(host, Math.min(30, delaySeconds * 2));
                }
            }
        }, delaySeconds * 1000L);
    }

    private void timers(Map<?, ?> data) {
        List<Cards.Timer> next = Collections.unmodifiableList(Cards.timers(data));
        timers = next;
        // A press on a timer that went finds no entry to answer; its note goes with it.
        Set<String> keys = new HashSet<>();
        if (settings.timers != null) for (Cards.Timer timer : next) keys.add(settings.timers.key + "/" + timer.id);
        pending.keySet().removeIf(key -> key.indexOf('/') >= 0 && !keys.contains(key));
        feedback.keySet().removeIf(key -> key.indexOf('/') >= 0 && !keys.contains(key));
        refresh();
    }

    private synchronized void answered(String key, Cards.Pending sent, boolean ok, String error) {
        // Stopped, or the activity was removed or changed while the call was out.
        if (!alive || pending.get(key) != sent) return;
        Settings.Activity activity = settings.followed(key);
        Double reported = activity == null ? null : Cards.number(heard.get(activity.entity), "temperature");
        if (ok && sent.target != null && (reported == null || Math.abs(reported - sent.target) > 1e-9)) sent.done = true;
        else pending.remove(key);
        long ms = ok ? SENT_MS : FAILED_MS;
        String said = ok ? capitalize(sent.label) + " sent" : failure(sent.label, error, key.indexOf('/') >= 0);
        feedback.put(key, new Cards.Feedback(said, !ok, clock().instant().plusMillis(ms)));
        refresh();
    }

    private synchronized void readAlarm(final PluginHost host, final int delaySeconds) {
        if (!alive || !awaitingAlarm || host != this.host) return;
        try {
            host.executeCommand("getAlarmState", Collections.<String, Object>emptyMap(), (ok, data, error) -> {
                synchronized (this) {
                    if (!alive || !awaitingAlarm || host != this.host) return; // An event already supplied a newer phase.
                    if (ok && data instanceof Map && alarm(((Map<?, ?>) data).get("phase"))) return;
                    retryAlarm(host, delaySeconds);
                }
            });
        } catch (IllegalStateException busy) {
            retryAlarm(host, delaySeconds);
        }
    }

    private void retryAlarm(PluginHost host, int delaySeconds) {
        later.run(() -> {
            try {
                readAlarm(host, Math.min(30, delaySeconds * 2));
            } catch (RuntimeException sessionEnded) {
                // On the main thread: a revoked host must not end the app.
            }
        }, delaySeconds * 1000L);
    }

    private boolean alarm(Object phase) {
        boolean active = "sunrise".equals(phase) || "ringing".equals(phase);
        if (!active && !"snoozed".equals(phase) && !"idle".equals(phase)) return false;
        if (awaitingAlarm || active != alarmActive) {
            boolean wasActive = alarmActive;
            awaitingAlarm = false;
            alarmActive = active;
            visibility(wasActive);
        }
        return true;
    }

    private void appearance(Map<?, ?> appearance) {
        boolean wasCleared = cleared, wasViewed = viewed;
        Object view = appearance.get("view");
        viewed = view != null;
        night = night(appearance);
        cleared = Boolean.TRUE.equals(appearance.get("widgetsHidden")) || "blank".equals(view)
            || Boolean.TRUE.equals(appearance.get("nowPlaying"));
        visibility(wasCleared || (wasViewed && view == null));
    }

    private void visibility(boolean confirmSaver) {
        // KS can clear its face or end an alarm just before announcing the screensaver has ended.
        if (held || confirmSaver) {
            saverRevision++;
            held = !alarmActive && !cleared && !Boolean.FALSE.equals(saverActive);
            if (held) ask(host, saverRevision, 0);
        }
        refresh();
    }

    /**
     * Reads the screensaver state at startup or before restoring cards. KS refuses while the plugin's own requests fill its
     * budget. Each of those answers or times out within 30 seconds (Home Assistant calls; KS commands within 10) and
     * frees its slot once its callback has run, so retries a second apart get through. After 40 it keeps asking every 30
     * seconds: a kiosk that never runs a screensaver sends no event to wait for.
     */
    private void ask(final PluginHost host, final int revision, final int attempt) {
        try {
            host.executeCommand("isScreensaverActive", Collections.<String, Object>emptyMap(), (ok, data, error) -> {
                synchronized (this) {
                    // A new event or confirmation supersedes this read.
                    if (!alive || revision != saverRevision) return;
                    if (!ok || !(data instanceof Boolean)) {
                        retrySaver(host, revision, attempt);
                        return;
                    }
                    saverActive = Boolean.TRUE.equals(data);
                    held = false;
                    refresh();
                }
            });
        } catch (IllegalStateException busy) {
            retrySaver(host, revision, attempt);
        }
    }

    private void retrySaver(PluginHost host, int revision, int attempt) {
        later.run(() -> {
            synchronized (this) {
                if (alive && revision == saverRevision) ask(host, revision, attempt + 1);
            }
        }, attempt < 40 ? 1_000 : 30_000);
    }


    /**
     * [text, background] from getScreensaverAppearance or its event while the Clock shows Night colors, else null. The
     * Flip style's card color goes behind the cards, or the night background. Colors are ARGB numbers: one above 2^31
     * arrives as a Long (or a Double), where intValue would clamp a Double, so the low 32 bits come through longValue.
     */
    static int[] night(Map<?, ?> appearance) {
        Object text = appearance.get("textColor"), card = appearance.get("cardColor"), background = appearance.get("backgroundColor");
        if (!Boolean.TRUE.equals(appearance.get("night")) || !(text instanceof Number)) return null;
        Object behind = card instanceof Number ? card : background instanceof Number ? background : null;
        return new int[] {(int) ((Number) text).longValue(), behind == null ? 0xFF000000 : (int) ((Number) behind).longValue()};
    }

    /** What went wrong, without "code:". A timeout may still have worked, so it says to look rather than retrying. */
    static String failure(String label, String error) {
        return failure(label, error, false);
    }

    /** [kiosk]: a timer control, which KS itself answers. */
    static String failure(String label, String error, boolean kiosk) {
        String text = error == null ? "" : error;
        if (kiosk && text.startsWith("timeout")) return "No answer from Kiosk Satellite. Check the timer before trying " + label + " again.";
        if (text.startsWith("timeout")) return "No answer from Home Assistant. Check the device before trying " + label + " again.";
        if (text.startsWith("busy") || text.startsWith("too_many")) return "Kiosk Satellite is busy. Try again.";
        int colon = text.indexOf(": ");
        String reason = colon >= 0 ? text.substring(colon + 2) : text;
        if (reason.length() > 120) reason = reason.substring(0, 119) + "…";
        return capitalize(label) + " failed" + (reason.isEmpty() ? "." : ": " + reason);
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static Set<String> keysOf(List<Settings.Activity> activities) {
        Set<String> keys = new LinkedHashSet<>();
        for (Settings.Activity activity : activities) keys.add(activity.key);
        return keys;
    }

    /** The overlay and its entities follow the screensaver and the preview: on while either shows, off once both end. */
    private void refresh() {
        if (!alive || host == null) return;
        // A Clock cleared of its widgets at night, or Now Playing, shows no cards either; Show preview still does.
        boolean overSaver = Boolean.TRUE.equals(saverActive) && !cleared && !awaitingAlarm && !alarmActive && !held;
        // Show over the dashboard (issue #2): while the screensaver is off, only cards whose Show condition holds.
        boolean overDashboard = settings.dashboard && Boolean.FALSE.equals(saverActive) && !previewing && !awaitingAlarm
            && !alarmActive;
        // With the setting on, the entities stay followed while the screensaver hides the cards too, so leaving it never
        // drops and resubscribes them (each change restarts KS's entity connection) or forgets what they said.
        boolean following = (overSaver || settings.dashboard || previewing) && !settings.followed.isEmpty();
        follow(following ? settings.entities : Collections.<String>emptySet());
        if (following) {
            lookUp();
        } else {
            // What Home Assistant could not answer is asked again at the next showing.
            unitAsked = false;
            platforms.values().removeIf(String::isEmpty);
            integrations.values().removeIf(String::isEmpty);
        }
        Cards.Board board = board();
        // Over the dashboard nothing is drawn, or takes touches, while no card shows.
        boolean wanted = following && (overSaver || previewing || overDashboard && !board.cards.isEmpty());
        OverlaySpec spec = settings.spec(!overDashboard);
        String key = Settings.key(spec);
        if (!board.equals(posted)) {
            // A view about to be hidden or replaced is not redrawn first, such as in day colors as a night Clock goes.
            overlay.show(board, wanted && shown && key.equals(shownSpec));
            posted = board;
        }
        try {
            if (wanted) {
                // Under KS's pages and menu on the dashboard; over everything with the screensaver or the preview.
                if (!shown || !key.equals(shownSpec)) {
                    try {
                        host.showOverlay(OVERLAY, spec, overlay);
                    } catch (IllegalStateException refused) {
                        // A refused move to another layer must not leave the old one, such as live buttons over KS's menu.
                        if (shown) {
                            host.hideOverlay(OVERLAY);
                            shown = false;
                        }
                        throw refused;
                    }
                    shown = true;
                    shownSpec = key;
                }
            } else if (shown) {
                host.hideOverlay(OVERLAY);
                shown = false;
            }
        } catch (IllegalStateException rateLimited) {
            // Over eight shows a second: try again once the second is over, as nothing else may come to.
            refreshLater(1_000);
        }
        report(board);
    }

    /**
     * Subscribes to the entities the cards need and drops the rest, as one batch: each change restarts KS's shared
     * entity connection, so unchanged entities are never touched. What a dropped entity said is forgotten with it, so
     * the next showing waits for fresh state instead of presenting old values as live.
     */
    private void follow(Set<String> needed) {
        for (Iterator<String> it = subscribed.iterator(); it.hasNext();) {
            String id = it.next();
            if (needed.contains(id)) continue;
            host.unsubscribe(ENTITY_EVENT + id);
            it.remove();
            heard.remove(id);
        }
        subscribeError = null;
        for (String id : needed) {
            if (subscribed.contains(id)) continue;
            try {
                host.subscribe(ENTITY_EVENT + id);
                subscribed.add(id);
            } catch (IllegalStateException | IllegalArgumentException refused) {
                // Tried again with the next event or settings change, or, KS being busy, half a minute on.
                subscribeError = "Kiosk Satellite did not follow " + id + ": " + refused.getMessage();
                if (refused instanceof IllegalStateException) refreshLater(30_000);
            }
        }
    }

    private Cards.Board board() {
        ZonedDateTime now = ZonedDateTime.now(clock());
        feedback.values().removeIf(f -> !f.until.isAfter(now.toInstant()));
        List<Cards.Card> cards = new ArrayList<>();
        for (Settings.Activity activity : settings.followed) {
            if (activity == settings.timers) {
                List<Cards.Timer> shownTimers = timers;
                if (shownTimers != null) {
                    for (Cards.Timer timer : shownTimers) {
                        String key = activity.key + "/" + timer.id;
                        cards.add(Cards.timerCard(activity, timer, pending.get(key), feedback.get(key), now));
                    }
                }
                continue;
            }
            if (temperatureUnit == null && !unitAsked && subscribed.contains(activity.entity) && Cards.needsUnit(activity, heard.get(activity.entity))) askUnit();
            Cards.Card card = card(activity, now);
            if (card != null) cards.add(card);
        }
        // The Clock's night colors are for the screensaver; the dashboard keeps the day ones.
        boolean dark = night != null && !Boolean.FALSE.equals(saverActive);
        return Cards.board(cards, settings, dark ? settings.style.night(night[0], night[1]) : settings.style);
    }

    private Cards.Card card(Settings.Activity activity, ZonedDateTime now) {
        String platform = platforms.get(activity.entity);
        String heading = Cards.heading(settings, activity, heard.get(activity.entity), platform == null ? null : integrations.get(platform));
        return Cards.card(activity, heard, pending.get(activity.key), feedback.get(activity.key), now, Locale.getDefault(), previewing,
            temperatureUnit, heading);
    }

    /**
     * Names the integration behind each card for the Integration heading: one registry read for every card entity
     * not known yet, then each integration's manifest, one call at a time, so it never crowds KS's 8 pending calls.
     * manifest/list is avoided: an empty list there answers with every integration loaded.
     */
    private void lookUp() {
        if (lookingUp || !Settings.INTEGRATION.equals(settings.heading)) return;
        List<String> unknown = new ArrayList<>();
        for (String id : settings.sources()) if (!platforms.containsKey(id)) unknown.add(id);
        String domain = null;
        if (unknown.isEmpty()) {
            for (String id : settings.sources()) {
                String platform = platforms.get(id);
                if (!platform.isEmpty() && !integrations.containsKey(platform)) {
                    domain = platform;
                    break;
                }
            }
            if (domain == null) return;
        }
        Map<String, Object> message = new HashMap<>();
        if (domain == null) {
            message.put("type", "config/entity_registry/get_entries");
            message.put("entity_ids", unknown);
        } else {
            message.put("type", "manifest/get");
            message.put("integration", domain);
        }
        final String asked = domain;
        try {
            host.haCall(message, (ok, data, error) -> named(unknown, asked, ok, data));
            lookingUp = true;
        } catch (IllegalStateException busy) {
            askAgainLater(); // the next refresh may be far off over the dashboard
        }
    }

    private synchronized void named(List<String> entities, String domain, boolean ok, Object data) {
        if (!alive) return;
        lookingUp = false;
        Map<?, ?> answer = ok && data instanceof Map ? (Map<?, ?>) data : Collections.emptyMap();
        if (!ok) askAgainLater();
        if (domain == null) {
            for (String id : entities) {
                Object entry = answer.get(id);
                Object platform = entry instanceof Map ? ((Map<?, ?>) entry).get("platform") : null;
                platforms.put(id, platform instanceof String ? (String) platform : "");
            }
        } else {
            Object name = answer.get("name");
            integrations.put(domain, name instanceof String ? ((String) name).trim() : "");
        }
        refresh();
    }

    /** One get_config call: Home Assistant's unit system sets the default temperature step. */
    private void askUnit() {
        unitAsked = true;
        try {
            host.haCall(Collections.<String, Object>singletonMap("type", "get_config"), (ok, data, error) -> {
                synchronized (this) {
                    if (!alive) return;
                    if (!ok || !(data instanceof Map)) {
                        askAgainLater();
                        return;
                    }
                    Object system = ((Map<?, ?>) data).get("unit_system");
                    Object unit = system instanceof Map ? ((Map<?, ?>) system).get("temperature") : null;
                    if (unit instanceof String) {
                        temperatureUnit = (String) unit;
                        refresh();
                    }
                }
            });
        } catch (IllegalStateException busy) {
            unitAsked = false; // the next refresh asks again
            askAgainLater(); // which over the dashboard may be far off
        }
    }

    /** One refresh queued at a time, for what KS turned away, since a quiet dashboard may send nothing else. */
    private void refreshLater(long millis) {
        if (!refreshQueued.add(millis)) return;
        later.run(() -> {
            synchronized (this) {
                refreshQueued.remove(millis);
                refresh();
            }
        }, millis);
    }

    /**
     * Over the dashboard the cards can follow for days, so what Home Assistant could not answer is not left until the
     * next showing: it is asked again in ten minutes.
     */
    private void askAgainLater() {
        if (lookupsQueued) return;
        lookupsQueued = true;
        later.run(() -> {
            synchronized (this) {
                lookupsQueued = false;
                unitAsked = false;
                platforms.values().removeIf(String::isEmpty);
                integrations.values().removeIf(String::isEmpty);
                refresh();
            }
        }, 600_000);
    }

    /** Looked up on each use, so a time zone change takes effect at once. */
    private Clock clock() {
        return clock != null ? clock : Clock.systemDefaultZone();
    }

    private void report(Cards.Board board) {
        if (settings.activities.isEmpty()) {
            host.status("Add an activity in Settings.", true);
            return;
        }
        List<String> problems = new ArrayList<>(settings.problems);
        if (subscribeError != null) problems.add(subscribeError);
        if (!problems.isEmpty()) {
            host.status(String.join(" ", problems), true);
        } else if (settings.followed.isEmpty()) {
            host.status("Every activity is turned off.", false);
        } else if (awaitingAlarm && !previewing && (Boolean.TRUE.equals(saverActive) || settings.dashboard)) {
            host.status("Waiting for Kiosk Satellite to report its alarm state.", false);
        } else {
            int n = settings.followed.size();
            int showing = board.cards.size();
            // Timers alone read no entity, so there is nothing to wait for from Home Assistant, nor a Show condition.
            boolean entities = !settings.entities.isEmpty();
            String timerNote = settings.timers == null ? ""
                : timersUnsupported ? " Timers need Kiosk Satellite 2026.12.11 or later."
                : timers == null ? " Waiting for Kiosk Satellite's timers."
                : timers.isEmpty() ? " No timers running." : "";
            host.status((n + (n == 1 ? " activity. " : " activities. ")
                + (shown ? showing + " showing now."
                    : settings.dashboard && saverActive == null ? "Waiting for Kiosk Satellite."
                    : settings.dashboard && Boolean.FALSE.equals(saverActive)
                        ? (alarmActive ? "Hidden during the alarm." : !board.cards.isEmpty() ? "Waiting to show them."
                            : !entities ? ""
                            : !settings.entities.stream().allMatch(id -> heard.containsKey(id) && (heard.get(id).known
                                || "missing".equals(heard.get(id).status) || "too_large".equals(heard.get(id).status)))
                                ? "Waiting for Home Assistant."
                            : "None meets its Show condition now.")
                    : "They show with the screensaver.") + timerNote).replace(".  ", ". ").trim(), false);
        }
    }
}
