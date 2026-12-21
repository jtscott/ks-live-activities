// SPDX-License-Identifier: Apache-2.0
package liveactivities.ks;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.*;
import me.jxl.kiosk.plugins.OverlayFactory;
import me.jxl.kiosk.plugins.OverlaySpec;
import me.jxl.kiosk.plugins.PluginHost;

/**
 * Settings, value mapping, visibility, actions and the subscription lifecycle against a fake KS host. Drawing the cards
 * needs a device. tools/test.py runs this once in UTC and once in America/Denver.
 */
public final class LiveActivitiesTest {
    static final ZoneId DENVER = ZoneId.of("America/Denver");
    static final Instant T0 = Instant.parse("2026-10-23T18:00:00Z"); // 12:00 in Denver
    static final ZonedDateTime NOW = T0.atZone(DENVER);

    /** KS's host as the plugin sees it, with KS's limits where the plugin must respect them. */
    static final class Host implements PluginHost {
        final Set<String> subscriptions = new LinkedHashSet<>();
        /** "+ha.entity.x", "-ha.entity.x", "show", "hide" in call order. */
        final List<String> log = new ArrayList<>();
        OverlaySpec spec;
        OverlayFactory factory;
        CommandCallback saverRead, appearanceRead;
        /** Plays KS 2026.10.39 and older, which ignore minAppVersion and refuse an event they do not know. */
        CommandCallback alarmRead;
        boolean alarmSupported, alarmBusy;
        /** Plays a host revoked at stop: its calls throw. */
        boolean revoked;
        int alarmReads;
        boolean older;
        /** Turns the screensaver read away the way KS does over its request limit. */
        boolean saverBusy;
        final List<Map<String, Object>> sent = new ArrayList<>();
        final List<CommandCallback> replies = new ArrayList<>();
        boolean busy, subscribeRefused;
        String status;
        boolean statusError;
        final List<String> results = new ArrayList<>();
        /** timers.state: refused as on KS before 2026.12.11, or busy. getTimers turned away as busy. */
        boolean timersOlder, timersBusy, timersReadBusy, controlBusy;
        CommandCallback timersRead;
        int timersReads;
        final List<Map<String, Object>> controls = new ArrayList<>();
        final List<CommandCallback> controlReplies = new ArrayList<>();

        public void executeCommand(String command, Map<String, Object> arguments, CommandCallback callback) {
            if (command.equals("getTimers")) {
                assert subscriptions.contains("timers.state") : "subscribe first, then read";
                if (timersReadBusy) throw new IllegalStateException("too_many_pending");
                timersRead = callback;
                timersReads++;
                return;
            }
            if (command.equals("controlTimer")) {
                if (controlBusy) throw new IllegalStateException("too_many_pending");
                controls.add(arguments);
                controlReplies.add(callback);
                return;
            }
            if (command.equals("getAlarmState")) {
                assert subscriptions.contains("alarm.state");
                if (alarmBusy) throw new IllegalStateException("too_many_pending");
                alarmReads++;
                if (revoked) throw new SecurityException("plugin session revoked");
                alarmRead = callback;
                return;
            }
            if (command.equals("getScreensaverAppearance")) {
                assert !older && subscriptions.contains("screensaver.appearance") : "subscribe first, then read";
                appearanceRead = callback;
                return;
            }
            assert command.equals("isScreensaverActive") : command;
            if (saverBusy) throw new IllegalStateException("too_many_pending");
            saverRead = callback;
        }
        public void subscribe(String event) {
            if (event.equals("alarm.state") && !alarmSupported) throw new IllegalArgumentException("Unknown event");
            if (older && event.equals("screensaver.appearance")) throw new IllegalArgumentException("Unknown event: " + event);
            if (event.equals("timers.state")) {
                if (timersOlder) throw new IllegalArgumentException("Unknown event: " + event);
                if (timersBusy) throw new IllegalStateException("too_many_requests");
                assert !subscriptions.contains(event) : "subscribed twice to " + event;
            }
            if (event.startsWith("ha.entity.")) {
                if (subscribeRefused) throw new IllegalStateException("too_many_requests");
                long entities = subscriptions.stream().filter(e -> e.startsWith("ha.entity.")).count();
                // KS silently ignores a 17th entity, so the plugin must never ask for one.
                assert entities < 16 || subscriptions.contains(event) : "a 17th entity subscription";
                assert !subscriptions.contains(event) : "subscribed twice to " + event;
                log.add("+" + event);
            }
            subscriptions.add(event);
        }
        public void unsubscribe(String event) {
            assert subscriptions.contains(event) : "unsubscribed from " + event + " without a subscription";
            subscriptions.remove(event);
            log.add("-" + event);
        }
        public void haCall(Map<String, Object> message, CommandCallback callback) {
            if (busy) throw new IllegalStateException("too_many_pending");
            sent.add(message);
            replies.add(callback);
        }
        /** Plays KS refusing more than eight shows a second. */
        boolean showBusy;
        public void showOverlay(String key, OverlaySpec spec, OverlayFactory factory) {
            if (showBusy) throw new IllegalStateException("too many overlay updates");
            assert key.equals(LiveActivitiesPlugin.OVERLAY) && factory != null;
            this.spec = spec;
            this.factory = factory;
            log.add("show");
        }
        public void hideOverlay(String key) { log.add("hide"); }
        public boolean setupResult(String run, String state, String message) { results.add(run + " " + state + ": " + message); return true; }
        public void showWindow(String title, String message, String button) {}
        public void hideWindow() {}
        public void log(String message) {}
        public void status(String message, boolean error) { status = message; statusError = error; }

        List<String> entityLog() {
            List<String> out = new ArrayList<>();
            for (String line : log) if (line.startsWith("+") || line.startsWith("-")) out.add(line);
            return out;
        }
        int count(String line) { return Collections.frequency(log, line); }
        Set<String> entities() {
            Set<String> out = new TreeSet<>();
            for (String s : subscriptions) if (s.startsWith("ha.entity.")) out.add(s.substring("ha.entity.".length()));
            return out;
        }
    }

    static Map<String, Object> map(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    static Map<String, Object> settings(Object... rowsThenPairs) {
        return map(rowsThenPairs);
    }

    static List<Object> rows(Object... rows) { return new ArrayList<>(Arrays.asList(rows)); }

    static Map<String, Object> value(String show, String entity, String attribute, Object... more) {
        Map<String, Object> row = map("show", show, "entity", entity, "attribute", attribute, "label", "", "unit", "", "min", 0, "max", 100);
        row.putAll(map(more));
        return row;
    }

    /** A complete activity row, as KS delivers it with every field filled in. */
    static Map<String, Object> activity(String type, String entity, Object... more) {
        Map<String, Object> row = map("type", type, "entity", entity, "enabled", true, "title", "", "icon", "", "layout", "Automatic",
            "values", new ArrayList<Object>(), "showWhen", "Always", "whenEntity", "", "whenStates", "", "controls", false,
            "action", "", "actionLabel", "");
        row.putAll(map(more));
        return row;
    }

    /** A vacuum's Controls rows, as KS saves them. */
    static List<Object> controls(String... picked) {
        List<Object> out = new ArrayList<>();
        for (String control : picked) out.add(map("control", control));
        return out;
    }

    static Map<String, Object> payload(String status, String state, Object... attributes) {
        return map("entityId", "x.y", "status", status, "state", state, "attributes", map(attributes), "time", "2026-10-23T18:00:00Z");
    }

    static Cards.Entity entity(String status, String state, Object... attributes) {
        return Cards.Entity.next(null, payload(status, state, attributes));
    }

    static void hear(LiveActivitiesPlugin plugin, String id, String status, String state, Object... attributes) {
        plugin.onEvent("ks.ha.entity." + id, payload(status, state, attributes));
    }

    static Settings.Activity first(Map<String, Object> row) {
        return Settings.parse(map("activities", rows(row))).activities.get(0);
    }

    static Cards.Card card(Map<String, Object> row, Map<String, Cards.Entity> heard) {
        return Cards.card(first(row), heard, null, null, NOW, Locale.US, false, null, "Home Assistant");
    }

    static Map<String, Cards.Entity> heard(Object... idsThenEntities) {
        Map<String, Cards.Entity> m = new HashMap<>();
        for (int i = 0; i < idsThenEntities.length; i += 2) m.put((String) idsThenEntities[i], (Cards.Entity) idsThenEntities[i + 1]);
        return m;
    }

    static String text(Cards.Value value) {
        return value == null ? null : value.format(NOW, Locale.US).replace(' ', ' '); // JDK 20+ puts a narrow space before PM
    }

    static Cards.Board board(LiveActivitiesPlugin plugin) { return plugin.overlay.board(); }

    /** A tap on the button as the card draws it now, which hands back the call it was drawn for. */
    static void tap(LiveActivitiesPlugin plugin, String key, String id) {
        String target = null;
        for (Cards.Card card : board(plugin).cards) if (card.key.equals(key) && card.action(id) != null) target = card.action(id).target;
        plugin.press(key, id, target);
    }
    static Cards.Card only(LiveActivitiesPlugin plugin) {
        Cards.Board b = board(plugin);
        assert b.cards.size() == 1 : b.cards.size();
        return b.cards.get(0);
    }

    public static void main(String[] args) {
        kioskAlarms();
        Locale.setDefault(Locale.US);
        settingsAndPositioning();
        values();
        visibility();
        progressAndTargets();
        actionsOnCards();
        lifecycle();
        actions();
        climateControls();
        touchGate();
        headingAndColors();
        integrationHeading();
        nightColors();
        nowPlaying();
        overDashboard();
        viewGoneAndAlarm();
        timerCards();
        kioskTimers();
        restart();
        System.out.println("LiveActivitiesTest passed in " + TimeZone.getDefault().getID());
    }

    static void settingsAndPositioning() {
        Settings empty = Settings.parse(new HashMap<String, Object>());
        assert empty.activities.isEmpty() && empty.followed.isEmpty() && empty.entities.isEmpty();
        assert empty.maxCards == 3 && empty.scale == 100 && empty.anchor.equals(OverlaySpec.TOP_LEFT);

        // Identity: type and entity, numbered among repeats, so a reorder or a new title keeps it and every kiosk agrees.
        Settings two = Settings.parse(map("activities", rows(activity("Vacuum", "vacuum.rex"), activity("Climate", "climate.hall"),
            activity("Vacuum", "vacuum.rex", "title", "Again"), activity("Custom", ""), "not a row")));
        List<String> keys = new ArrayList<>();
        for (Settings.Activity a : two.activities) keys.add(a.key);
        assert keys.equals(Arrays.asList("Vacuum:vacuum.rex", "Climate:climate.hall", "Vacuum:vacuum.rex#1")) : keys;
        Settings swapped = Settings.parse(map("activities", rows(activity("Climate", "climate.hall", "title", "Hall"), activity("Vacuum", "vacuum.rex"))));
        assert swapped.activities.get(0).key.equals("Climate:climate.hall") && swapped.activities.get(1).key.equals("Vacuum:vacuum.rex");

        // Values: an empty entity reads the activity's, the first row of each kind wins.
        Settings.Activity washer = first(activity("Appliance", "sensor.washer_state", "values", rows(
            value("Progress", "sensor.washer_progress", "", "min", 0, "max", 100),
            value("Primary value", "", "remaining"),
            value("Primary value", "sensor.ignored", ""),
            value("Secondary value", "binary_sensor.washer_door", "", "label", "Door"))));
        assert washer.values.get(Settings.PRIMARY).entity.equals("sensor.washer_state") && washer.values.get(Settings.PRIMARY).attribute.equals("remaining");
        assert washer.values.get(Settings.SECONDARY).label.equals("Door");
        assert washer.entities().equals(new LinkedHashSet<>(Arrays.asList("sensor.washer_state", "sensor.washer_progress", "binary_sensor.washer_door")));

        // Conditions: states are trimmed and lowercased, the condition entity defaults to the activity's.
        Settings.Activity conditional = first(activity("Appliance", "sensor.dw", "showWhen", "When state is", "whenStates", " Run, pause ,, "));
        assert conditional.whenStates.equals(new LinkedHashSet<>(Arrays.asList("run", "pause"))) && conditional.whenEntity.equals("sensor.dw");
        assert first(activity("Appliance", "sensor.dw", "showWhen", "When state is", "whenEntity", "binary_sensor.dw_on")).entities().contains("binary_sensor.dw_on");
        assert !first(activity("Appliance", "sensor.dw", "whenEntity", "binary_sensor.dw_on")).entities().contains("binary_sensor.dw_on") : "Always reads no condition entity";

        // Controls apply to their own types only: hidden fields keep their saved values.
        assert !first(activity("Custom", "sensor.x", "controls", true)).controls;
        assert !first(activity("Vacuum", "vacuum.rex", "controls", true)).controls : "the Cooler/Warmer switch is Climate's";
        assert first(activity("Vacuum", "vacuum.rex", "controls", true)).vacuumControls.isEmpty() : "the old switch picks no vacuum controls";
        assert first(activity("Climate", "climate.hall", "controls", true)).controls;
        Settings.Activity picked = first(activity("Vacuum", "vacuum.rex", "vacuumControls", controls("Locate", "Pause", "Bogus", "Locate", "Dock")));
        assert picked.vacuumControls.equals(Arrays.asList("Locate", "Pause", "Dock")) : "in order, each once, unknown ones dropped";
        assert first(activity("Custom", "sensor.x", "vacuumControls", controls("Pause"))).vacuumControls.isEmpty() : "only a vacuum has them";
        assert first(activity("Vacuum", "vacuum.rex", "action", "script.go")).action.isEmpty();
        assert first(activity("Custom", "sensor.x", "action", "script.go")).action.equals("script.go");

        // KS follows 16 entities. An activity that would pass it is left out whole and named; disabled ones cost nothing.
        List<Object> many = rows(activity("Custom", "sensor.off", "enabled", false));
        for (int i = 0; i < 5; i++) {
            many.add(activity("Custom", "sensor.a" + i, "values", rows(value("Primary value", "sensor.b" + i, ""), value("Secondary value", "sensor.c" + i, ""))));
        }
        Settings crowded = Settings.parse(map("activities", many));
        assert crowded.followed.size() == 5 && crowded.entities.size() == 15 && !crowded.entities.contains("sensor.off");
        many.add(activity("Custom", "sensor.a0")); // shares an entity, so it fits
        many.add(activity("Custom", "sensor.d", "values", rows(value("Primary value", "sensor.e", ""))));
        many.add(activity("Custom", "sensor.f"));
        Settings full = Settings.parse(map("activities", many));
        assert full.entities.size() == 16 && full.followed.size() == 7 : full.entities.size();
        assert full.problems.size() == 1 && full.problems.get(0).startsWith("sensor.d is left out") : full.problems;

        // Setup mistakes reach the status.
        Settings wrong = Settings.parse(map("activities", rows(activity("Vacuum", "sensor.rex", "title", "Rex"), activity("Climate", "sensor.t"),
            activity("Custom", "sensor.x", "action", "light.kitchen"), activity("Custom", "sensor.y", "showWhen", "When state is"),
            activity("Custom", "sensor.z", "values", rows(value("Progress", "", "", "min", 50, "max", 50))))));
        assert wrong.problems.equals(Arrays.asList("Rex: Vacuum needs a vacuum entity.", "sensor.t: Climate needs a climate entity.",
            "sensor.x: the action must be a script or a button.", "sensor.y: list the states it shows for.",
            "sensor.z: the progress maximum must be above its minimum.")) : wrong.problems;

        // Screensaver Agenda's positions: every one maps to its anchor, an unknown one to the top left.
        String[][] positions = {
            {"Top left", OverlaySpec.TOP_LEFT, "left"}, {"Top middle", OverlaySpec.TOP, "center"}, {"Top right", OverlaySpec.TOP_RIGHT, "right"},
            {"Left middle", OverlaySpec.LEFT, "left"}, {"Center", OverlaySpec.CENTER, "center"}, {"Right middle", OverlaySpec.RIGHT, "right"},
            {"Bottom left", OverlaySpec.BOTTOM_LEFT, "left"}, {"Bottom middle", OverlaySpec.BOTTOM, "center"}, {"Bottom right", OverlaySpec.BOTTOM_RIGHT, "right"},
            {"Custom", OverlaySpec.TOP_LEFT, "left"}, {"Sideways", OverlaySpec.TOP_LEFT, "left"}};
        for (String[] p : positions) {
            Settings s = Settings.parse(map("position", p[0]));
            assert s.anchor.equals(p[1]) && s.align().equals(p[2]) : p[0] + " -> " + s.anchor + " " + s.align();
            OverlaySpec spec = s.spec();
            // Always touchable: "+N more" can appear whenever a short screen leaves a card out.
            assert spec.onTop() && !spec.closeOnBack() && spec.touchable() && spec.anchor().equals(p[1]);
        }
        // Custom: x and y from the top left with no inset. Presets: an inset that grows with Size, and x and y ignored.
        OverlaySpec custom = Settings.parse(map("position", "Custom", "x", 40.0, "y", 180.0)).spec();
        assert custom.anchor().equals(OverlaySpec.TOP_LEFT) && custom.offsetX() == 40 && custom.offsetY() == 180 && custom.inset() == 0;
        OverlaySpec clamped = Settings.parse(map("position", "Custom", "x", -5, "y", 99999)).spec();
        assert clamped.offsetX() == 0 && clamped.offsetY() == 4096;
        OverlaySpec corner = Settings.parse(map("position", "Bottom right", "x", 40.0, "y", 180.0, "scale", 150)).spec();
        assert corner.offsetX() == 0 && corner.offsetY() == 0 && corner.insetLeft() == 36 && corner.insetBottom() == 36;
        assert Settings.parse(map("position", "Top left")).spec().inset() == 24;
        assert Settings.key(Settings.parse(map("position", "Center", "x", 40.0)).spec()).equals(Settings.key(Settings.parse(map("position", "Center", "x", 41.0)).spec()))
            : "hidden x does not count";
        assert !Settings.key(Settings.parse(map("position", "Custom", "x", 40.0)).spec()).equals(Settings.key(Settings.parse(map("position", "Custom", "x", 41.0)).spec()));
        Settings sized = Settings.parse(map("maxCards", 9, "scale", 500));
        assert sized.maxCards == 6 && sized.scale == 200 && Settings.parse(map("maxCards", 0)).maxCards == 1;
    }

    static void values() {
        // States with units, numbers by size, and the kiosk's decimal separator.
        assert text(Cards.read(entity("available", "80", "unit_of_measurement", "%"), "", "", Locale.US)).equals("80%");
        assert text(Cards.read(entity("available", "1234.6", "unit_of_measurement", "W"), "", "", Locale.US)).equals("1235 W");
        assert text(Cards.read(entity("available", "21.53", "unit_of_measurement", "°C"), "", "", Locale.US)).equals("21.5°C");
        assert text(Cards.read(entity("available", "0.123", "unit_of_measurement", "kWh"), "", "", Locale.US)).equals("0.12 kWh");
        assert text(Cards.read(entity("available", "3.5", "unit_of_measurement", "kW"), "", "MW", Locale.US)).equals("3.5 MW") : "the row's unit wins";
        assert Cards.number(21.5, Locale.GERMANY).equals("21,5") && Cards.number(-0.001, Locale.US).equals("0") && Cards.number(-3.25, Locale.US).equals("-3.25");
        assert Cards.temperature(22, 0.5, Locale.US).equals("22.0°") && Cards.temperature(72, 1, Locale.US).equals("72°");
        assert Cards.temperature(21.5, Double.NaN, Locale.US).equals("21.5°");

        // Unknown, unavailable and missing are each named, never zero, off or done.
        assert text(Cards.read(entity("unknown", "unknown"), "", "", Locale.US)).equals("Unknown");
        assert text(Cards.read(entity("unavailable", "unavailable"), "", "", Locale.US)).equals("Unavailable");
        assert text(Cards.read(entity("missing", null), "", "", Locale.US)).equals("Not found");
        assert text(Cards.read(entity("too_large", null), "", "", Locale.US)).equals("Too large");
        assert text(Cards.read(null, "", "", Locale.US)).equals(Cards.NONE);
        assert text(Cards.read(entity("connecting", null), "", "", Locale.US)).equals(Cards.NONE);

        // Attributes: numbers, yes/no, words, and nothing for missing, null or structured values.
        Cards.Entity vacuum = entity("available", "cleaning", "fan_speed", "turbo_max", "battery", 80, "charging", false, "rooms", Arrays.asList("a", "b"), "error", null);
        assert text(Cards.read(vacuum, "battery", "%", Locale.US)).equals("80%");
        assert text(Cards.read(vacuum, "charging", "", Locale.US)).equals("No");
        assert text(Cards.read(vacuum, "fan_speed", "", Locale.US)).equals("Turbo max");
        assert text(Cards.read(vacuum, "rooms", "", Locale.US)).equals(Cards.NONE);
        assert text(Cards.read(vacuum, "error", "", Locale.US)).equals(Cards.NONE);
        assert text(Cards.read(vacuum, "nonexistent", "", Locale.US)).equals(Cards.NONE);
        assert text(Cards.read(vacuum, "", "", Locale.US)).equals("Cleaning");

        // Malformed numbers stay words: Java would read NaN, Infinity, hex and 1d as numbers.
        for (String bad : new String[] {"NaN", "Infinity", "0x10", "1d", "12abc", "", " ", "1e309", "-1e309"}) assert Cards.parse(bad) == null : bad;
        assert Cards.parse("-3.5") == -3.5 && Cards.parse("1e3") == 1000 && Cards.parse(" 42 ") == 42;
        assert text(Cards.read(entity("available", "NaN"), "", "", Locale.US)).equals("NaN");
        assert Cards.number(entity("available", "NaN"), "") == null && Cards.number(entity("unknown", "unknown"), "") == null;
        assert Cards.number(entity("available", "x", "t", Double.NaN), "t") == null;

        // Finish times count down in whole minutes, rounded up. A past one shows its time, never "done".
        Cards.Value finish = Cards.read(entity("available", "2026-10-23T19:04:00+00:00", "device_class", "timestamp"), "", "", Locale.US);
        assert finish.until != null && text(finish).equals("1h 4m");
        assert Cards.remaining(T0.plusSeconds(30), NOW, Locale.US).equals("1m");
        assert Cards.remaining(T0.plusSeconds(86400 + 3 * 3600 + 60), NOW, Locale.US).equals("1d 3h");
        String past = Cards.remaining(T0.minusSeconds(3600), NOW, Locale.US).replace(' ', ' ');
        assert past.equals("11:00 AM") : past;
        assert Cards.remaining(T0.minusSeconds(3600), T0.atZone(ZoneOffset.UTC), Locale.US).replace(' ', ' ').equals("5:00 PM") : "in UTC";
        String yesterday = Cards.remaining(T0.minusSeconds(86400), NOW, Locale.US).replace(' ', ' ');
        assert yesterday.equals("10/22/26, 12:00 PM") : yesterday;
        assert Cards.instant("2026-10-23T19:04:00") == null && Cards.instant("2026-10-23") == null && Cards.instant("not a time at all, really") == null;
        assert Cards.instant("2026-10-23T19:04:00.123456+00:00") != null;
        // Durations: Home Assistant's duration sensors in any unit.
        assert text(Cards.read(entity("available", "64", "device_class", "duration", "unit_of_measurement", "min"), "", "", Locale.US)).equals("1h 4m");
        assert text(Cards.read(entity("available", "3600", "device_class", "duration", "unit_of_measurement", "s"), "", "", Locale.US)).equals("1h");
        assert text(Cards.read(entity("available", "1.5", "device_class", "duration", "unit_of_measurement", "h"), "", "", Locale.US)).equals("1h 30m");
        assert text(Cards.read(entity("available", "2", "device_class", "duration", "unit_of_measurement", "d"), "", "", Locale.US)).equals("2d");
        assert text(Cards.read(entity("available", "45", "unit_of_measurement", "min"), "", "", Locale.US)).equals("45 min") : "only duration sensors become 1h 4m";
        assert Cards.humanize("heat_cool").equals("Heat cool") && Cards.humanize(" ").equals(Cards.NONE) && Cards.humanize("Door Locked").equals("Door Locked");

        // A lost connection keeps what was last heard, marked as such; missing and too large drop it.
        Cards.Entity live = entity("available", "cleaning", "supported_features", 8212);
        Cards.Entity lost = Cards.Entity.next(live, payload("disconnected", null));
        assert lost.status.equals("disconnected") && "cleaning".equals(lost.state) && lost.known;
        assert Cards.Entity.next(lost, payload("connecting", null)).known;
        assert !Cards.Entity.next(live, payload("missing", null)).known && Cards.Entity.next(live, payload("missing", null)).state == null;
        assert Cards.connection(Arrays.asList(live, live)).equals(Cards.LIVE);
        assert Cards.connection(Arrays.asList(live, null)).equals(Cards.CONNECTING) : "an entity not heard yet";
        assert Cards.connection(Arrays.asList(live, entity("connecting", null))).equals(Cards.CONNECTING);
        assert Cards.connection(Arrays.asList(live, lost)).equals(Cards.RECONNECTING);
        assert Cards.connection(Arrays.asList(entity("disconnected", null))).equals(Cards.UNAVAILABLE) : "never connected";
        assert Cards.connection(Arrays.asList(lost, entity("not_configured", null))).equals(Cards.UNAVAILABLE);
        assert Cards.connection(Arrays.asList(entity("missing", null), entity("unavailable", "unavailable"))).equals(Cards.LIVE)
            : "a missing or unavailable entity is Home Assistant speaking, not a lost connection";
    }

    static void visibility() {
        Map<String, Object> always = activity("Appliance", "sensor.dw", "title", "Dishwasher");
        assert card(always, heard()) == null : "nothing heard yet";
        assert card(always, heard("sensor.dw", entity("available", "Eco 50°C"))).status.text.equals("Eco 50°C");
        assert card(activity("Appliance", "sensor.dw", "enabled", false), heard("sensor.dw", entity("available", "run"))) == null;

        Map<String, Object> running = activity("Appliance", "sensor.dw", "showWhen", "When state is", "whenStates", "run, pause");
        assert card(running, heard("sensor.dw", entity("available", "run"))) != null;
        assert card(running, heard("sensor.dw", entity("available", "Run"))) != null : "states match regardless of case";
        assert card(running, heard("sensor.dw", entity("available", "ready"))) == null;
        assert card(running, heard("sensor.dw", entity("unknown", "unknown"))) == null : "unknown is not run";
        assert card(running, heard("sensor.dw", entity("missing", null))) == null;
        assert card(activity("Appliance", "sensor.dw", "showWhen", "When state is", "whenStates", "unknown"), heard("sensor.dw", entity("unknown", "unknown"))) != null
            : "unknown matches when listed";
        // A paused activity is still shown, and still live.
        Cards.Card paused = card(running, heard("sensor.dw", entity("available", "pause")));
        assert paused.live() && paused.status.text.equals("Pause");

        Map<String, Object> notOff = activity("Custom", "sensor.ev_power", "showWhen", "When state is not", "whenEntity", "binary_sensor.ev_charging", "whenStates", "off");
        Cards.Entity power = entity("available", "7.2", "unit_of_measurement", "kW");
        assert card(notOff, heard("sensor.ev_power", power, "binary_sensor.ev_charging", entity("available", "on"))) != null;
        assert card(notOff, heard("sensor.ev_power", power, "binary_sensor.ev_charging", entity("available", "off"))) == null;
        assert card(notOff, heard("sensor.ev_power", power)) == null : "an unheard condition never shows";
        // unknown and unavailable never pass as "not off": only When state is shows them, and only when listed.
        assert card(notOff, heard("sensor.ev_power", power, "binary_sensor.ev_charging", entity("unknown", "unknown"))) == null;
        assert card(notOff, heard("sensor.ev_power", power, "binary_sensor.ev_charging", entity("unavailable", "unavailable"))) == null;
        assert card(notOff, heard("sensor.ev_power", power, "binary_sensor.ev_charging", entity("available", "Unavailable"))) == null : "in any case";
        Map<String, Object> notOffListed = activity("Custom", "sensor.ev_power", "showWhen", "When state is not", "whenEntity", "binary_sensor.ev_charging", "whenStates", "off, unknown");
        assert card(notOffListed, heard("sensor.ev_power", power, "binary_sensor.ev_charging", entity("unknown", "unknown"))) == null;
        assert card(notOffListed, heard("sensor.ev_power", power, "binary_sensor.ev_charging", entity("available", "on"))) != null;
        Map<String, Object> isListed = activity("Custom", "sensor.ev_power", "showWhen", "When state is", "whenEntity", "binary_sensor.ev_charging", "whenStates", "on, unavailable");
        assert card(isListed, heard("sensor.ev_power", power, "binary_sensor.ev_charging", entity("unavailable", "unavailable"))) != null;
        assert card(isListed, heard("sensor.ev_power", power, "binary_sensor.ev_charging", entity("unknown", "unknown"))) == null : "unknown is not listed";
        Cards.Card previewed = Cards.card(first(notOff), heard("sensor.ev_power", power, "binary_sensor.ev_charging", entity("unknown", "unknown")), null, null, NOW, Locale.US, true, null, "Home Assistant");
        assert previewed != null && previewed.note.startsWith("Hidden outside the preview") : "the preview still shows it, with the reason";

        // A card shown when the connection drops stays, saying Reconnecting over its last values.
        Cards.Entity run = entity("available", "run");
        Cards.Card dropped = card(running, heard("sensor.dw", Cards.Entity.next(run, payload("disconnected", null))));
        assert dropped != null && dropped.connection.equals(Cards.RECONNECTING) && !dropped.live() && dropped.status.text.equals("Run");

        // The preview shows a hidden card too, and says why it would be hidden.
        Cards.Card preview = Cards.card(first(running), heard("sensor.dw", entity("available", "ready")), null, null, NOW, Locale.US, true, null, "Home Assistant");
        assert preview != null && preview.note.startsWith("Hidden outside the preview") && !preview.noteError;

        // Title and icon: the setting, else the entity's own, else the type's.
        assert card(always, heard("sensor.dw", entity("available", "run", "friendly_name", "Bosch", "icon", "mdi:dishwasher"))).title.equals("Dishwasher");
        Cards.Card named = card(activity("Appliance", "sensor.dw"), heard("sensor.dw", entity("available", "run", "friendly_name", "Bosch", "icon", "mdi:dishwasher")));
        assert named.title.equals("Bosch") && named.icon.equals("mdi:dishwasher");
        Cards.Card plain = card(activity("Vacuum", "vacuum.rex"), heard("vacuum.rex", entity("available", "docked")));
        assert plain.title.equals("vacuum.rex") && plain.icon.equals("mdi:robot-vacuum") && plain.layout.equals(Settings.STATUS);

        // Order follows the settings, never the values. The board keeps every card, so "+N more" can open them all.
        List<Cards.Card> eight = new ArrayList<>();
        for (String id : new String[] {"sensor.h", "sensor.a", "sensor.g", "sensor.b", "sensor.f", "sensor.c", "sensor.e", "sensor.d"}) {
            eight.add(card(activity("Custom", id, "action", "script.go"), heard(id, entity("available", "1"))));
        }
        Cards.Board stack = Cards.board(eight, Settings.parse(map("maxCards", 3, "position", "Bottom right", "scale", 120)), Settings.Style.THEMED);
        assert stack.cards.size() == 8 && stack.limit == 3 && stack.overflow() == 5 && stack.align.equals("right") && stack.scale == 120;
        assert stack.cards.get(0).key.equals("Custom:sensor.h") && stack.cards.get(7).key.equals("Custom:sensor.d");
        assert stack.cards.get(7).actions.toString().equals("[run]") : "an overflow card keeps its controls for the expanded list";
        assert Cards.board(eight.subList(0, 2), Settings.parse(map("maxCards", 3)), Settings.Style.THEMED).overflow() == 0;

        // Narrow cards: the value column takes at most 45% of what the icon and gaps leave, measured on the card as
        // drawn, so the title and status never lose their width. 240 dp card at 100%: 208 inside, 196 offered.
        int value = ActivityOverlay.cap(196, 44, ActivityOverlay.VALUE_SHARE);
        assert value == 68 && 208 - 44 - 12 - value == 84 : value;
        for (int inside = 56; inside <= 2000; inside++) {
            int column = ActivityOverlay.cap(inside - 12, 44, ActivityOverlay.VALUE_SHARE);
            int title = inside - 44 - 12 - column;
            assert title >= 0 && title >= column : inside + " dp leaves the title " + title;
        }
        assert ActivityOverlay.cap(30, 44, ActivityOverlay.VALUE_SHARE) == 0 : "no room, no column";
        int chip = ActivityOverlay.cap(192, 0, ActivityOverlay.CHIP_SHARE);
        assert chip == 77 && (208 - 16 - chip) / 2 >= 57 : "each reading keeps 30% of the row";

        // Buttons wrap rather than squeeze their labels, in order, in balanced rows. Natural widths at 100%: padding 24,
        // icon 18 and its gap 6, plus the label; Stop, Pause, Dock and Locate come to about 82, 88, 84 and 94 dp.
        int[] fourLabelled = {88, 84, 94, 82};
        assert ActivityOverlay.columns(fourLabelled, 208, 8) == 2 : "240 dp card: two rows of two, each 100 dp";
        assert ActivityOverlay.columns(fourLabelled, 328, 8) == 2 : "360 dp card: three would fit, but two and two beats three and one";
        assert ActivityOverlay.columns(fourLabelled, 400, 8) == 4 : "wide enough for all four";
        int[] threeLabelled = {88, 84, 94};
        assert ActivityOverlay.columns(threeLabelled, 328, 8) == 3 : "the usual card keeps three in a row";
        assert ActivityOverlay.columns(threeLabelled, 208, 8) == 2 : "a narrow card wraps the third, which then takes the row";
        assert ActivityOverlay.columns(new int[] {46, 46, 46, 46}, 208, 8) == 4 : "icon-only buttons (24 padding, 22 icon) stay in one row";
        assert ActivityOverlay.columns(new int[] {300, 80}, 208, 8) == 1 && ActivityOverlay.columns(new int[0], 208, 8) == 0;
        for (int width = 60; width <= 1200; width++) {
            int k = ActivityOverlay.columns(fourLabelled, width, 8);
            int cell = (width - 8 * (k - 1)) / k;
            for (int natural : fourLabelled) assert k == 1 || natural <= cell : width + " dp squeezes a label";
        }

        // Fitting the screen: whole cards leave from the end, down to none, and "+N more" always has room when needed.
        int[] heights = {100, 100, 100};
        assert Cards.fit(heights, 10, 30, 400, 0) == 3 : "320 fits";
        assert Cards.fit(heights, 10, 30, 320, 0) == 3;
        assert Cards.fit(heights, 10, 30, 250, 0) == 2 : "two cards and the more button";
        assert Cards.fit(heights, 10, 30, 249, 0) == 1;
        assert Cards.fit(heights, 10, 30, 140, 0) == 1 : "a card, a gap and the button";
        assert Cards.fit(heights, 10, 30, 139, 0) == 0 : "a card that cannot fit whole is left out, not cut off";
        assert Cards.fit(heights, 10, 30, 50, 0) == 0 : "only +3 more shows";
        assert Cards.fit(new int[] {100}, 10, 30, 100, 0) == 1 : "a lone card that fits needs no button";
        assert Cards.fit(new int[] {100}, 10, 30, 99, 0) == 0;
        assert Cards.fit(new int[] {200, 200, 200}, 12, 0, 412, 0) == 2 : "with no button, no gap is kept for one";
        assert Cards.fit(heights, 10, 30, 320, 2) == 2 : "Maximum cards already left some out, so the button needs room";
        assert Cards.fit(new int[0], 10, 30, 320, 0) == 0 && Cards.fit(new int[0], 10, 30, 320, 4) == 0;
    }

    static void progressAndTargets() {
        Map<String, Object> washer = activity("Appliance", "sensor.washer_state", "values", rows(value("Progress", "sensor.washer_progress", "")));
        Cards.Card half = card(washer, heard("sensor.washer_state", entity("available", "run"), "sensor.washer_progress", entity("available", "47", "unit_of_measurement", "%")));
        assert half.layout.equals(Settings.PROGRESS) && Math.abs(half.progress - 0.47) < 1e-9 && text(half.primary).equals("47%");
        assert card(washer, heard("sensor.washer_state", entity("available", "run"), "sensor.washer_progress", entity("available", "120"))).progress == 1.0;
        Cards.Card below = card(washer, heard("sensor.washer_state", entity("available", "run"), "sensor.washer_progress", entity("available", "-5")));
        assert below.progress == 0.0 && text(below.primary).equals("0%");
        Cards.Card unknown = card(washer, heard("sensor.washer_state", entity("available", "run"), "sensor.washer_progress", entity("unknown", "unknown")));
        assert unknown.progress == null && text(unknown.primary).equals("Unknown") : "no bar, and never 0%";
        assert card(washer, heard("sensor.washer_state", entity("available", "run"))).progress == null : "a progress entity not heard yet";
        Cards.Card overflowing = card(washer, heard("sensor.washer_state", entity("available", "run"), "sensor.washer_progress", entity("available", "1e309")));
        assert overflowing.progress == null && text(overflowing.primary).equals("1e309") : "infinity is not a full bar";
        // A range: an EV charging from 20 to 80 kWh.
        Map<String, Object> ev = activity("Custom", "sensor.ev", "values", rows(value("Progress", "", "", "min", 20, "max", 80)));
        assert Math.abs(card(ev, heard("sensor.ev", entity("available", "50"))).progress - 0.5) < 1e-9;
        Map<String, Object> empty = activity("Custom", "sensor.ev", "values", rows(value("Progress", "", "", "min", 80, "max", 20)));
        Cards.Card bad = card(empty, heard("sensor.ev", entity("available", "50")));
        assert bad.progress == null && text(bad.primary).equals(Cards.NONE);
        // Time left on the right when bound, the bar below; the dishwasher layout.
        Map<String, Object> dishwasher = activity("Appliance", "sensor.dw_state", "title", "Dishwasher", "values", rows(
            value("Progress", "sensor.dw_progress", ""), value("Primary value", "sensor.dw_finish", ""),
            value("Status", "sensor.dw_program", ""), value("Secondary value", "binary_sensor.dw_door", "", "label", "Door")));
        Cards.Card dw = card(dishwasher, heard("sensor.dw_state", entity("available", "run"), "sensor.dw_progress", entity("available", "40"),
            "sensor.dw_finish", entity("available", "2026-10-23T19:04:00+00:00", "device_class", "timestamp"), "sensor.dw_program", entity("available", "eco_50"),
            "binary_sensor.dw_door", entity("available", "off")));
        assert text(dw.primary).equals("1h 4m") && text(dw.status).equals("Eco 50") && dw.secondaryLabel.equals("Door") && text(dw.secondary).equals("Off");
        assert Math.abs(dw.progress - 0.4) < 1e-9 && dw.live();

        // Climate: current and target, the mode under the title and what it is doing between them.
        Map<String, Object> thermostat = activity("Climate", "climate.hall", "title", "Hallway");
        Cards.Entity heating = entity("available", "heat", "current_temperature", 21.5, "temperature", 22, "hvac_action", "heating", "target_temp_step", 0.5);
        Cards.Card hall = card(thermostat, heard("climate.hall", heating));
        assert hall.layout.equals(Settings.CURRENT_TARGET) && text(hall.current).equals("21.5°") && text(hall.target).equals("22.0°");
        assert hall.operating.equals("Heating") && text(hall.status).equals("Heat mode") && hall.currentLabel.equals("Current") && hall.targetLabel.equals("Target");
        Cards.Card off = card(thermostat, heard("climate.hall", entity("available", "off", "current_temperature", 19, "temperature", null)));
        assert text(off.status).equals("Off") && text(off.target).equals(Cards.NONE) && off.operating == null;
        Cards.Card range = card(thermostat, heard("climate.hall", entity("available", "heat_cool", "current_temperature", 21, "target_temp_low", 20, "target_temp_high", 24, "target_temp_step", 0.5)));
        assert text(range.target).equals("20.0° – 24.0°") && text(range.status).equals("Heat cool mode");
        assert text(card(thermostat, heard("climate.hall", entity("available", "heat"))).current).equals(Cards.NONE);
        // Any entity can fill the current/target layout, with its own labels.
        Map<String, Object> pool = activity("Custom", "sensor.pool", "values", rows(value("Current", "", "", "label", "Water"), value("Target", "input_number.pool_target", "", "label", "Goal")));
        Cards.Card water = card(pool, heard("sensor.pool", entity("available", "27.3", "unit_of_measurement", "°C"), "input_number.pool_target", entity("available", "28.0")));
        assert water.layout.equals(Settings.CURRENT_TARGET) && text(water.current).equals("27.3°C") && text(water.target).equals("28") && water.currentLabel.equals("Water");
        // An explicit layout wins over Automatic.
        assert card(activity("Climate", "climate.hall", "layout", "Status"), heard("climate.hall", heating)).layout.equals(Settings.STATUS);
    }

    static void actionsOnCards() {
        int all = Cards.VACUUM_PAUSE | Cards.VACUUM_RETURN_HOME | Cards.VACUUM_START;
        Map<String, Object> rex = activity("Vacuum", "vacuum.rex", "vacuumControls", controls("Pause", "Dock"));
        assert card(rex, heard("vacuum.rex", entity("available", "cleaning", "supported_features", all))).actions.toString().equals("[pause, dock]");
        assert card(rex, heard("vacuum.rex", entity("available", "paused", "supported_features", all))).actions.toString().equals("[resume, dock]");
        assert card(rex, heard("vacuum.rex", entity("available", "docked", "supported_features", all))).actions.isEmpty() : "no row without actions";
        assert card(rex, heard("vacuum.rex", entity("available", "returning", "supported_features", all))).actions.isEmpty();
        assert card(rex, heard("vacuum.rex", entity("unavailable", "unavailable", "supported_features", all))).actions.isEmpty();
        assert card(rex, heard("vacuum.rex", entity("available", "cleaning", "supported_features", Cards.VACUUM_RETURN_HOME))).actions.toString().equals("[dock]")
            : "no Pause for a vacuum that cannot pause";
        assert card(rex, heard("vacuum.rex", entity("available", "paused", "supported_features", Cards.VACUUM_PAUSE))).actions.isEmpty() : "no Resume without START";
        assert card(activity("Vacuum", "vacuum.rex"), heard("vacuum.rex", entity("available", "cleaning", "supported_features", all))).actions.isEmpty() : "controls off";
        Cards.Entity cleaning = entity("available", "cleaning", "supported_features", all);
        Cards.Card reconnecting = card(rex, heard("vacuum.rex", Cards.Entity.next(cleaning, payload("connecting", null))));
        assert reconnecting.actions.toString().equals("[pause (off), dock (off)]") : "kept in place but off while not live";

        // Picked controls: only those, in their order, each when the vacuum supports it and it applies now.
        int every = all | Cards.VACUUM_STOP | Cards.VACUUM_LOCATE;
        Map<String, Object> mine = activity("Vacuum", "vacuum.rex", "vacuumControls", controls("Pause", "Dock", "Locate"));
        assert card(mine, heard("vacuum.rex", entity("available", "cleaning", "supported_features", every))).actions.toString().equals("[pause, dock, locate]");
        assert card(mine, heard("vacuum.rex", entity("available", "paused", "supported_features", every))).actions.toString().equals("[resume, dock, locate]");
        assert card(mine, heard("vacuum.rex", entity("available", "docked", "supported_features", every))).actions.toString().equals("[locate]")
            : "Locate works on the dock too";
        assert card(mine, heard("vacuum.rex", entity("available", "returning", "supported_features", every))).actions.toString().equals("[locate]");
        assert card(mine, heard("vacuum.rex", entity("unavailable", "unavailable", "supported_features", every))).actions.isEmpty();
        assert card(mine, heard("vacuum.rex", entity("available", "cleaning", "supported_features", all))).actions.toString().equals("[pause, dock]")
            : "no Locate for a vacuum that cannot locate";
        Map<String, Object> others = activity("Vacuum", "vacuum.rex", "vacuumControls", controls("Locate", "Stop", "Start"));
        assert card(others, heard("vacuum.rex", entity("available", "cleaning", "supported_features", every))).actions.toString().equals("[locate, stop]")
            : "in the order picked";
        assert card(others, heard("vacuum.rex", entity("available", "docked", "supported_features", every))).actions.toString().equals("[locate, start]");
        assert card(others, heard("vacuum.rex", entity("available", "returning", "supported_features", every))).actions.toString().equals("[locate, stop]");
        assert card(activity("Vacuum", "vacuum.rex"), heard("vacuum.rex", entity("available", "cleaning", "supported_features", every))).actions.isEmpty()
            : "none picked, none shown";
        Cards.Action locate = card(mine, heard("vacuum.rex", entity("available", "docked", "supported_features", every))).action("locate");
        assert locate.label.equals("Locate") && locate.icon.equals("mdi:map-marker") && locate.target.equals("vacuum.locate vacuum.rex");
        assert Cards.call(first(mine), "locate", null).get("service").equals("locate");
        assert Cards.call(first(others), "start", null).get("service").equals("start") && Cards.call(first(others), "stop", null).get("service").equals("stop");

        // Scripts and buttons, labelled from their ID unless named.
        Cards.Card script = card(activity("Appliance", "sensor.dw", "action", "script.pause_dishwasher"), heard("sensor.dw", entity("available", "run")));
        assert script.actions.size() == 1 && script.actions.get(0).label.equals("Pause dishwasher") && script.actions.get(0).icon.equals("mdi:play");
        Cards.Card button = card(activity("Custom", "sensor.dw", "action", "button.dw_start", "actionLabel", "Start"), heard("sensor.dw", entity("available", "ready")));
        assert button.actions.get(0).label.equals("Start") && button.actions.get(0).icon.equals("mdi:gesture-tap-button");
        assert card(activity("Custom", "sensor.dw", "action", "light.kitchen"), heard("sensor.dw", entity("available", "on"))).actions.isEmpty();

        // Climate steps stay on the grid and inside the limits.
        Cards.Entity limits = entity("available", "heat", "min_temp", 7, "max_temp", 22.2);
        assert Cards.adjusted(limits, 21.3, 0.5, 1) == 22.0 && Cards.adjusted(limits, 22.0, 0.5, -1) == 21.5;
        assert Cards.adjusted(limits, 22.0, 0.5, 1) == 22.2 : "up to the limit";
        assert Cards.adjusted(limits, 22.2, 0.5, 1) == null && Cards.adjusted(limits, 7, 0.5, -1) == null;
        assert Cards.adjusted(limits, 20, Double.NaN, 1) == null : "no step known yet";
        assert Cards.step(entity("available", "heat", "target_temp_step", 0.1), null) == 0.1;
        assert Double.isNaN(Cards.step(entity("available", "heat"), null)) && Cards.step(entity("available", "heat"), "°F") == 1 && Cards.step(entity("available", "heat"), "°C") == 0.5;
        Map<String, Object> climate = activity("Climate", "climate.hall", "controls", true);
        Cards.Card atMax = card(climate, heard("climate.hall", entity("available", "heat", "temperature", 22, "max_temp", 22, "target_temp_step", 0.5, "supported_features", 1)));
        assert atMax.actions.toString().equals("[cooler, warmer (off)]") : atMax.actions;
        assert card(climate, heard("climate.hall", entity("available", "off", "temperature", 22, "supported_features", 1))).actions.isEmpty() : "nothing to adjust while off";
        assert card(climate, heard("climate.hall", entity("available", "heat", "temperature", 22, "target_temp_step", 0.5, "supported_features", 0))).actions.isEmpty()
            : "no target temperature feature";
        assert card(climate, heard("climate.hall", entity("available", "heat", "temperature", 22, "supported_features", 1))).actions.toString().equals("[cooler (off), warmer (off)]")
            : "off until the unit system gives a step";

        // Each action names its call, which its button hands back with a press.
        assert Cards.target(first(rex), "pause").equals("vacuum.pause vacuum.rex") && Cards.target(first(rex), "dock").equals("vacuum.return_to_base vacuum.rex");
        assert Cards.target(first(climate), "warmer").equals("climate.set_temperature climate.hall");
        assert Cards.target(first(activity("Custom", "sensor.x", "action", "button.go")), "run").equals("button.press button.go");
        assert card(rex, heard("vacuum.rex", entity("available", "cleaning", "supported_features", all))).action("pause").target.equals("vacuum.pause vacuum.rex");

        // The calls each action sends.
        assert Cards.call(first(rex), "pause", null).toString().equals("{type=call_service, domain=vacuum, service=pause, target={entity_id=vacuum.rex}}");
        assert Cards.call(first(rex), "resume", null).get("service").equals("start");
        assert Cards.call(first(rex), "dock", null).get("service").equals("return_to_base");
        assert Cards.call(first(climate), "warmer", 22.5).toString().equals("{type=call_service, domain=climate, service=set_temperature, target={entity_id=climate.hall}, service_data={temperature=22.5}}");
        assert Cards.call(first(activity("Custom", "sensor.x", "action", "script.go")), "run", null).toString().equals("{type=call_service, domain=script, service=turn_on, target={entity_id=script.go}}")
            : "script.turn_on returns at once";
        assert Cards.call(first(activity("Custom", "sensor.x", "action", "input_button.go")), "run", null).get("domain").equals("input_button");
    }

    static void lifecycle() {
        // Nothing to show: no entities, no overlay, and the status says what to do.
        Host bare = new Host();
        LiveActivitiesPlugin none = new LiveActivitiesPlugin();
        none.start(bare, new HashMap<String, Object>());
        bare.saverRead.onResult(true, true, null);
        assert bare.entities().isEmpty() && bare.log.isEmpty() && bare.statusError && bare.status.equals("Add an activity in Settings.");

        Host host = new Host();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        plugin.clock = Clock.fixed(T0, DENVER);
        Map<String, Object> rex = activity("Vacuum", "vacuum.rex", "title", "Rex", "vacuumControls", controls("Pause", "Dock"));
        plugin.start(host, map("activities", rows(rex)));
        assert host.subscriptions.equals(new LinkedHashSet<>(Arrays.asList("screensaver.state", "screensaver.appearance"))) && host.log.isEmpty() : "nothing followed until it can show";
        assert !host.statusError && host.status.equals("1 activity. They show with the screensaver.") : host.status;

        // The screensaver: one overlay, the entity followed, and a card once Home Assistant speaks.
        host.saverRead.onResult(true, true, null);
        assert host.log.equals(Arrays.asList("+ha.entity.vacuum.rex", "show")) : host.log;
        assert host.spec.onTop() && host.spec.touchable() && !host.spec.closeOnBack() && host.spec.anchor().equals(OverlaySpec.TOP_LEFT);
        assert board(plugin).cards.isEmpty() : "no card before the first state";
        hear(plugin, "vacuum.rex", "connecting", null);
        assert only(plugin).connection.equals(Cards.CONNECTING) && text(only(plugin).status).equals(Cards.NONE);
        hear(plugin, "vacuum.rex", "available", "cleaning", "supported_features", 8212, "friendly_name", "Roborock");
        Cards.Card cleaning = only(plugin);
        assert cleaning.live() && cleaning.title.equals("Rex") && text(cleaning.status).equals("Cleaning") && cleaning.actions.toString().equals("[pause, dock]");
        assert host.count("show") == 1 : "state changes update the view in place";
        assert host.status.equals("1 activity. 1 showing now.") : host.status;

        // Looks only: no Home Assistant traffic. A new place replaces the overlay; a new title only redraws.
        int entityLines = host.entityLog().size();
        Map<String, Object> renamed = activity("Vacuum", "vacuum.rex", "title", "Rex II", "vacuumControls", controls("Pause", "Dock"), "icon", "mdi:robot");
        plugin.configure(map("activities", rows(renamed), "scale", 120));
        assert host.entityLog().size() == entityLines && host.count("show") == 2 : "Size moves the inset, so the overlay is replaced";
        assert only(plugin).title.equals("Rex II") && board(plugin).scale == 120;
        plugin.configure(map("activities", rows(renamed), "scale", 120, "maxCards", 4));
        assert host.count("show") == 2 && host.entityLog().size() == entityLines;
        Cards.Board before = board(plugin);
        plugin.configure(map("activities", rows(renamed), "scale", 120, "maxCards", 4, "x", 300, "y", 500));
        assert host.count("show") == 2 && board(plugin) == before : "hidden x and y change nothing";
        plugin.configure(map("activities", rows(renamed), "scale", 120, "maxCards", 4, "x", 300, "y", 500, "position", "Custom"));
        assert host.count("show") == 3 && host.spec.offsetX() == 300 && host.spec.offsetY() == 500 && host.spec.inset() == 0;
        plugin.configure(map("activities", rows(renamed), "scale", 120, "maxCards", 4, "x", 301, "y", 500, "position", "Custom"));
        assert host.count("show") == 4 && host.spec.offsetX() == 301;

        // A new value adds just its entity; KS's shared connection restarts once for it, the rest stay.
        Map<String, Object> withBattery = activity("Vacuum", "vacuum.rex", "title", "Rex II", "vacuumControls", controls("Pause", "Dock"),
            "values", rows(value("Secondary value", "sensor.rex_battery", "", "label", "Battery")));
        plugin.configure(map("activities", rows(withBattery)));
        assert host.entityLog().subList(entityLines, host.entityLog().size()).equals(Collections.singletonList("+ha.entity.sensor.rex_battery")) : host.entityLog();
        assert only(plugin).connection.equals(Cards.CONNECTING) : "the battery has not spoken yet";
        hear(plugin, "sensor.rex_battery", "available", "80", "unit_of_measurement", "%");
        assert only(plugin).live() && only(plugin).secondaryLabel.equals("Battery") && text(only(plugin).secondary).equals("80%");

        // The connection drops: the card stays with its last values, says Reconnecting, and its buttons go off.
        hear(plugin, "vacuum.rex", "disconnected", null);
        hear(plugin, "sensor.rex_battery", "disconnected", null);
        Cards.Card lost = only(plugin);
        assert lost.connection.equals(Cards.RECONNECTING) && text(lost.status).equals("Cleaning") && text(lost.secondary).equals("80%");
        assert lost.actions.toString().equals("[pause (off), dock (off)]");
        hear(plugin, "vacuum.rex", "connecting", null);
        hear(plugin, "sensor.rex_battery", "connecting", null);
        assert only(plugin).connection.equals(Cards.RECONNECTING);
        hear(plugin, "vacuum.rex", "available", "cleaning", "supported_features", 8212);
        hear(plugin, "sensor.rex_battery", "available", "79", "unit_of_measurement", "%");
        assert only(plugin).live() && text(only(plugin).secondary).equals("79%");
        // KS without Home Assistant: Unavailable, never Live.
        hear(plugin, "sensor.rex_battery", "not_configured", null);
        assert only(plugin).connection.equals(Cards.UNAVAILABLE);
        hear(plugin, "sensor.rex_battery", "available", "79", "unit_of_measurement", "%");

        // The screensaver ends: every entity let go, the overlay hidden, and late events ignored.
        plugin.onEvent("ks.screensaver.state", map("active", false));
        assert host.entities().isEmpty() && host.log.get(host.log.size() - 1).equals("hide");
        hear(plugin, "vacuum.rex", "available", "docked");
        assert host.entities().isEmpty();
        // The start-up read answering late cannot turn it back on: the event is newer.
        host.saverRead.onResult(true, true, null);
        assert host.entities().isEmpty() && host.log.get(host.log.size() - 1).equals("hide");
        // The next showing starts fresh: old values never come back as live.
        plugin.onEvent("ks.screensaver.state", map("active", true));
        assert host.entities().equals(new TreeSet<>(Arrays.asList("vacuum.rex", "sensor.rex_battery")));
        assert board(plugin).cards.isEmpty();
        hear(plugin, "vacuum.rex", "connecting", null);
        assert only(plugin).connection.equals(Cards.CONNECTING) && text(only(plugin).status).equals(Cards.NONE) : "Connecting, not Reconnecting over stale values";

        // Removing an activity lets go of its entities.
        plugin.configure(map("activities", rows(activity("Custom", "sensor.solar_power"))));
        assert host.entities().equals(Collections.singleton("sensor.solar_power")) : host.entities();
        assert board(plugin).cards.isEmpty();
        plugin.configure(map("activities", new ArrayList<Object>()));
        assert host.entities().isEmpty() && host.log.get(host.log.size() - 1).equals("hide") && host.status.equals("Add an activity in Settings.");

        // Screensaver and preview overlap: the overlay and subscriptions stay until both end, with no second subscribe.
        Host both = new Host();
        LiveActivitiesPlugin overlap = new LiveActivitiesPlugin();
        overlap.start(both, map("activities", rows(activity("Custom", "sensor.solar_power"))));
        overlap.execute("preview", new HashMap<String, Object>());
        assert both.log.equals(Arrays.asList("+ha.entity.sensor.solar_power", "show"));
        overlap.onEvent("ks.screensaver.state", map("active", true));
        overlap.execute("endPreview", new HashMap<String, Object>());
        assert both.log.equals(Arrays.asList("+ha.entity.sensor.solar_power", "show")) : both.log;
        overlap.execute("preview", new HashMap<String, Object>());
        overlap.onEvent("ks.screensaver.state", map("active", false));
        assert both.log.equals(Arrays.asList("+ha.entity.sensor.solar_power", "show"));
        overlap.execute("endPreview", new HashMap<String, Object>());
        assert both.log.equals(Arrays.asList("+ha.entity.sensor.solar_power", "show", "-ha.entity.sensor.solar_power", "hide")) : both.log;
        // The settings page buttons run the same preview and report on their run.
        overlap.onEvent("settings.button", map("id", "showPreview", "run", "r1"));
        assert both.log.get(both.log.size() - 1).equals("show") && both.results.get(0).startsWith("r1 success: Showing every enabled activity");
        overlap.onEvent("settings.button", map("id", "hidePreview", "run", "r2"));
        assert both.log.get(both.log.size() - 1).equals("hide") && both.results.get(1).equals("r2 success: Preview hidden.");
        overlap.onEvent("settings.button", map("id", "somethingElse", "run", "r3"));
        assert both.results.size() == 2;
        boolean rejected = false;
        try { overlap.execute("nope", new HashMap<String, Object>()); } catch (IllegalArgumentException expected) { rejected = true; }
        assert rejected;

        // Eight visible activities with Maximum cards 3: all eight reach the overlay, which shows three and opens the rest.
        Host eightHost = new Host();
        LiveActivitiesPlugin eight = new LiveActivitiesPlugin();
        List<Object> eightRows = new ArrayList<>();
        for (int i = 0; i < 8; i++) eightRows.add(activity("Custom", "sensor.e" + i));
        eight.start(eightHost, map("activities", eightRows, "maxCards", 3));
        eight.execute("preview", new HashMap<String, Object>());
        for (int i = 0; i < 8; i++) hear(eight, "sensor.e" + i, "available", String.valueOf(i));
        assert board(eight).cards.size() == 8 && board(eight).limit == 3 && board(eight).overflow() == 5;
        assert eightHost.status.equals("8 activities. 8 showing now.") : eightHost.status;

        // Too many entities: the activity is left out and named in the status; KS never sees a 17th.
        List<Object> many = new ArrayList<>();
        for (int i = 0; i < 4; i++) many.add(activity("Custom", "sensor.a" + i, "values", rows(value("Primary value", "sensor.b" + i, ""),
            value("Secondary value", "sensor.c" + i, ""), value("Progress", "sensor.d" + i, ""))));
        many.add(activity("Custom", "sensor.extra", "title", "Extra"));
        Host busyHost = new Host();
        LiveActivitiesPlugin crowded = new LiveActivitiesPlugin();
        crowded.start(busyHost, map("activities", many));
        crowded.execute("preview", new HashMap<String, Object>());
        assert busyHost.entities().size() == 16 && busyHost.statusError && busyHost.status.startsWith("Extra is left out") : busyHost.status;

        // A refused subscribe shows in the status and is tried again with the next change.
        Host refusing = new Host();
        refusing.subscribeRefused = true;
        LiveActivitiesPlugin retry = new LiveActivitiesPlugin();
        List<Runnable> later = new ArrayList<>();
        retry.later = (task, millis) -> {
            assert millis == 30_000;
            later.add(task);
        };
        retry.start(refusing, map("activities", rows(activity("Custom", "sensor.solar_power"))));
        retry.execute("preview", new HashMap<String, Object>());
        assert refusing.entities().isEmpty() && refusing.statusError && refusing.status.contains("did not follow sensor.solar_power") : refusing.status;
        assert later.size() == 1 : "one retry queued, as a quiet dashboard may send no event";
        refusing.subscribeRefused = false;
        later.remove(0).run();
        assert refusing.entities().equals(Collections.singleton("sensor.solar_power")) && !refusing.statusError;
        retry.onEvent("ks.screensaver.state", map("active", true));
        assert refusing.entities().equals(Collections.singleton("sensor.solar_power")) && !refusing.statusError;

        // After stop, late replies and presses do nothing.
        retry.stop();
        retry.onEvent("ks.ha.entity.sensor.solar_power", payload("available", "3"));
        refusing.saverRead.onResult(true, false, null);
        tap(retry, "Custom:sensor.solar_power", "run");
        assert refusing.sent.isEmpty();
    }

    static void actions() {
        Host host = new Host();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        Instant[] now = {T0};
        plugin.clock = new Clock() {
            public ZoneId getZone() { return DENVER; }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { return now[0]; }
        };
        String rex = "Vacuum:vacuum.rex";
        Map<String, Object> vacuum = activity("Vacuum", "vacuum.rex", "vacuumControls", controls("Pause", "Dock"));
        Map<String, Object> dishwasher = activity("Appliance", "sensor.dw", "action", "script.pause_dishwasher");
        plugin.start(host, map("activities", rows(vacuum, dishwasher)));
        plugin.execute("preview", new HashMap<String, Object>());
        hear(plugin, "vacuum.rex", "available", "cleaning", "supported_features", 8212);
        hear(plugin, "sensor.dw", "available", "run");

        // One press, one call. A second press while it is out does nothing.
        tap(plugin, rex, "pause");
        tap(plugin, rex, "pause");
        tap(plugin, rex, "dock");
        assert host.sent.size() == 1 && host.sent.get(0).get("service").equals("pause");
        Cards.Card waiting = board(plugin).cards.get(0);
        assert waiting.note.equals("Sending Pause…") && waiting.actions.toString().equals("[pause (off), dock (off)]");
        assert board(plugin).cards.get(1).actions.toString().equals("[run]") : "other cards keep working";
        host.replies.get(0).onResult(true, map("context", map()), null);
        Cards.Card sent = board(plugin).cards.get(0);
        assert sent.note.equals("Pause sent") && !sent.noteError && sent.noteUntil == T0.toEpochMilli() + LiveActivitiesPlugin.SENT_MS;
        assert sent.actions.toString().equals("[pause, dock]") : "the state still says cleaning until Home Assistant reports";
        hear(plugin, "vacuum.rex", "available", "paused", "supported_features", 8212);
        assert board(plugin).cards.get(0).actions.toString().equals("[resume, dock]");

        // A failure says so and goes after a while. Nothing is sent again on its own.
        tap(plugin, rex, "resume");
        host.replies.get(1).onResult(false, map("code", "home_assistant_error", "message", "Vacuum is offline"), "home_assistant_error: Vacuum is offline");
        Cards.Card failed = board(plugin).cards.get(0);
        assert failed.note.equals("Resume failed: Vacuum is offline") && failed.noteError && host.sent.size() == 2;
        now[0] = T0.plusMillis(LiveActivitiesPlugin.FAILED_MS + 1);
        hear(plugin, "vacuum.rex", "available", "paused", "supported_features", 8212);
        assert board(plugin).cards.get(0).note == null : "the note expired";

        // A timeout may still have worked: it says to check, and sends nothing more.
        tap(plugin, rex, "dock");
        host.replies.get(2).onResult(false, map("code", "timeout"), "timeout: No answer within 25 seconds");
        assert board(plugin).cards.get(0).note.startsWith("No answer from Home Assistant. Check the device") && host.sent.size() == 3;
        assert board(plugin).cards.get(0).actions.toString().equals("[resume, dock]") : "the person may try again";

        // KS busy: nothing went out, so the card says to try again and takes another press.
        host.busy = true;
        tap(plugin, "Appliance:sensor.dw", "run");
        assert host.sent.size() == 3 && board(plugin).cards.get(1).note.equals("Kiosk Satellite is busy. Try again.") && board(plugin).cards.get(1).noteError;
        host.busy = false;
        tap(plugin, "Appliance:sensor.dw", "run");
        assert host.sent.size() == 4 && host.sent.get(3).get("domain").equals("script");

        // Removed while its call is out: the late reply is dropped.
        plugin.configure(map("activities", rows(vacuum)));
        host.replies.get(3).onResult(false, null, "service_not_found: Script not found");
        assert board(plugin).cards.size() == 1 && board(plugin).cards.get(0).key.equals(rex);
        plugin.configure(map("activities", rows(vacuum, dishwasher)));
        hear(plugin, "sensor.dw", "available", "run");
        assert board(plugin).cards.get(1).note == null : "added back, it carries no word from the old call";
        plugin.configure(map("activities", rows(vacuum)));

        // Not live: buttons off, presses ignored.
        hear(plugin, "vacuum.rex", "disconnected", null);
        tap(plugin, rex, "dock");
        assert host.sent.size() == 4;
        // A tap held back while the state changed lands on the button that was under the finger. Pause is no longer
        // offered once the vacuum is paused, so the plugin's own check drops it. Unknown cards are ignored too.
        hear(plugin, "vacuum.rex", "available", "paused", "supported_features", 8212);
        tap(plugin, rex, "pause");
        tap(plugin, "Vacuum:vacuum.other", "dock");
        assert host.sent.size() == 4;

        // A finger held on Pause while settings make the same button run another script: the old tap is dropped.
        Host held = new Host();
        LiveActivitiesPlugin washer = new LiveActivitiesPlugin();
        String key = "Appliance:sensor.washer_current_status";
        Map<String, Object> pausing = activity("Appliance", "sensor.washer_current_status", "action", "script.pause_washer", "actionLabel", "Pause");
        washer.start(held, map("activities", rows(pausing)));
        washer.execute("preview", new HashMap<String, Object>());
        hear(washer, "sensor.washer_current_status", "available", "running");
        String drawnFor = only(washer).action("run").target;
        assert drawnFor.equals("script.turn_on script.pause_washer") : drawnFor;
        washer.configure(map("activities", rows(activity("Appliance", "sensor.washer_current_status", "action", "script.start_washer", "actionLabel", "Pause"))));
        assert only(washer).action("run").label.equals("Pause") : "same key, same button, same label";
        washer.press(key, "run", drawnFor);
        assert held.sent.isEmpty() : "the tap was for pause_washer, so start_washer is not sent";
        tap(washer, key, "run");
        assert held.sent.size() == 1 && held.sent.get(0).get("target").equals(Collections.singletonMap("entity_id", "script.start_washer"))
            : "the button as drawn now runs what it now says";
        washer.press(key, "run", null);
        washer.press(key, "run", "script.turn_on script.start_washer");
        assert held.sent.size() == 1 : "a call is out, and a tap without its call is never sent";

        assert LiveActivitiesPlugin.failure("pause", "unknown_error").equals("Pause failed: unknown_error");
        assert LiveActivitiesPlugin.failure("pause", null).equals("Pause failed.");
        assert LiveActivitiesPlugin.failure("pause", "home_assistant_error: " + new String(new char[200]).replace('\0', 'x')).length() < 140;
    }

    /**
     * Redraws wait from finger down until the tap's click has run, so a value changing mid-tap cannot cancel it. The
     * queue stands in for the main looper; draw mirrors render, which asks the gate first.
     */
    static void touchGate() {
        ActivityOverlay.Gate gate = new ActivityOverlay.Gate();
        Deque<Runnable> looper = new ArrayDeque<>();
        int[] drawn = {0}, clicks = {0};
        Runnable draw = () -> { if (gate.ask()) drawn[0]++; };
        Runnable click = () -> {
            assert drawn[0] == 0 : "the click runs before any redraw replaces its button";
            clicks[0]++;
        };
        assert gate.ask() : "no finger down: draw now";

        // A Home Assistant update queued its redraw before Android posted the click: redraw, click, release.
        gate.press();
        looper.add(draw);
        looper.add(click);
        gate.up(looper::add, draw);
        while (!looper.isEmpty()) looper.poll().run();
        assert clicks[0] == 1 && drawn[0] == 1 : clicks[0] + " clicks, " + drawn[0] + " redraws";

        // A redraw queued between the click and the release waits too: click, redraw, release.
        drawn[0] = 0;
        clicks[0] = 0;
        gate.press();
        looper.add(click);
        looper.add(draw);
        gate.up(looper::add, draw);
        while (!looper.isEmpty()) looper.poll().run();
        assert clicks[0] == 1 && drawn[0] == 1;

        // A tap with no update draws nothing extra.
        drawn[0] = 0;
        gate.press();
        gate.up(looper::add, draw);
        while (!looper.isEmpty()) looper.poll().run();
        assert drawn[0] == 0 && gate.ask();

        // The release of a tap that ended cannot open the gate on the next one already down.
        gate.press();
        gate.up(looper::add, draw);
        gate.press();
        looper.add(draw);
        while (!looper.isEmpty()) looper.poll().run();
        assert drawn[0] == 0 && !gate.ask() : "still held for the second finger";
        gate.up(looper::add, draw);
        while (!looper.isEmpty()) looper.poll().run();
        assert drawn[0] == 1 && gate.ask();

        // A view removed mid-gesture never hears finger up, so reset opens the gate.
        gate.press();
        gate.ask();
        gate.reset();
        assert gate.ask();
    }

    static void headingAndColors() {
        // Defaults: Home Assistant without a dash, and the KS theme's colors throughout.
        Settings plain = Settings.parse(new HashMap<String, Object>());
        assert plain.heading.equals("Home Assistant") && plain.headingText.isEmpty() && plain.style.equals(Settings.Style.THEMED);
        Map<String, Object> washer = activity("Appliance", "sensor.washer_current_status", "title", "Washer");
        Settings.Activity a = first(washer);
        Cards.Entity source = entity("available", "running", "friendly_name", "Washer Current status");
        assert Cards.heading(plain, a, source, "LG ThinQ").equals("Home Assistant") : "only Integration names the integration";
        Settings integration = Settings.parse(map("heading", "Integration"));
        assert Cards.heading(integration, a, source, "LG ThinQ").equals("LG ThinQ");
        assert Cards.heading(integration, a, source, null).equals("Home Assistant") : "until Home Assistant names it";
        assert Cards.heading(integration, a, source, "").equals("Home Assistant") : "or when it cannot";
        Settings named = Settings.parse(map("heading", "Entity name"));
        assert Cards.heading(named, a, source, null).equals("Washer Current status");
        assert Cards.heading(named, a, entity("available", "running"), null).equals("sensor.washer_current_status");
        assert Cards.heading(named, a, null, null).equals("sensor.washer_current_status");
        assert Cards.heading(Settings.parse(map("heading", "Custom", "headingText", " Laundry ")), a, source, null).equals("Laundry");
        assert Cards.heading(Settings.parse(map("heading", "Custom")), a, source, null).isEmpty() : "empty shows the icon alone";
        assert Cards.heading(Settings.parse(map("heading", "Sideways")), a, source, "LG ThinQ").equals("Home Assistant");

        // Colors: Custom applies the palette; Theme ignores saved custom colors, which KS keeps while hidden.
        Map<String, Object> palette = map("background", "#112233", "outline", "#445566", "text", "#FFFFFF", "secondaryText", "#AABBCC",
            "accent", "#ff8800", "controls", "#000000", "opacity", 62.0, "bar", "Gradient", "barColor", "#488284", "barEnd", "#749C6F");
        Settings themed = Settings.parse(palette);
        assert themed.style.background == null && themed.style.accent == null && themed.style.controls == null : "Theme keeps the theme's roles";
        assert themed.style.opacity == 62 : "opacity applies in both modes";
        palette.put("palette", "Custom");
        Settings.Style own = Settings.parse(palette).style;
        assert own.background == 0xFF112233 && own.outline == 0xFF445566 && own.text == 0xFFFFFFFF && own.secondaryText == 0xFFAABBCC;
        assert own.accent == 0xFFFF8800 && own.controls == 0xFF000000 : "black is a color, not the theme";
        assert own.bar.equals("Gradient") && own.barColor == 0xFF488284 && own.barEnd == 0xFF749C6F;
        assert Settings.color("#12345") == null && Settings.color("red") == null && Settings.color(null) == null && Settings.color("#GG0000") == null;
        assert Settings.parse(map("opacity", 5)).style.opacity == 20 && Settings.parse(map("opacity", 500)).style.opacity == 100;
        // The bar: Theme uses the accent, Solid one color, Gradient two. Colors a mode hides do not count.
        Settings.Style solid = Settings.parse(map("bar", "Solid", "barColor", "#FF0000", "barEnd", "#00FF00")).style;
        assert solid.bar.equals("Solid") && solid.barColor == 0xFFFF0000 && solid.barEnd == null;
        Settings.Style theme = Settings.parse(map("bar", "Theme", "barColor", "#FF0000", "barEnd", "#00FF00")).style;
        assert theme.barColor == null && theme.barEnd == null && theme.equals(Settings.Style.THEMED);
        assert Settings.parse(map("bar", "Rainbow")).style.bar.equals("Theme");
        assert !plain.style.iconOnly && Settings.parse(map("buttonStyle", "Icon only")).style.iconOnly;
        assert !Settings.parse(map("buttonStyle", "Icon only")).style.equals(Settings.Style.THEMED) : "a looks change, so the cards redraw";
        assert Settings.parse(map("palette", "Custom")).style.background == null : "a missing color follows the theme";

        // Heading and colors are looks only: they redraw the cards with no Home Assistant traffic.
        Host host = new Host();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        plugin.start(host, map("activities", rows(washer)));
        plugin.execute("preview", new HashMap<String, Object>());
        hear(plugin, "sensor.washer_current_status", "available", "running", "friendly_name", "Washer Current status");
        assert only(plugin).heading.equals("Home Assistant");
        int lines = host.log.size();
        plugin.configure(map("activities", rows(washer), "heading", "Entity name", "palette", "Custom", "accent", "#FF8800", "bar", "Gradient",
            "barColor", "#488284", "barEnd", "#749C6F", "opacity", 80));
        assert host.log.size() == lines && host.sent.isEmpty() : "no subscribe, no overlay rebuild, no call";
        assert only(plugin).heading.equals("Washer Current status") && board(plugin).style.accent == 0xFFFF8800 && board(plugin).style.opacity == 80;
        plugin.configure(map("activities", rows(washer), "heading", "Custom", "headingText", "Laundry"));
        assert only(plugin).heading.equals("Laundry") && board(plugin).style.equals(Settings.Style.THEMED) && host.sent.isEmpty();
    }

    /** The Integration heading reads each card entity's integration from Home Assistant once, a call at a time. */
    static void integrationHeading() {
        Host host = new Host();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        List<Runnable> lookupWaits = new ArrayList<>();
        plugin.later = (task, millis) -> lookupWaits.add(task);
        Map<String, Object> washer = activity("Appliance", "sensor.washer_current_status", "title", "Washer",
            "values", rows(value("Primary value", "sensor.washer_remaining_time", "")));
        Map<String, Object> dryer = activity("Appliance", "sensor.dryer_current_status", "title", "Dryer");
        Map<String, Object> solar = activity("Custom", "sensor.solar_power", "title", "Solar");
        plugin.start(host, map("activities", rows(washer, dryer, solar), "heading", "Integration"));
        assert host.sent.isEmpty() : "nothing is read until the cards can show";
        plugin.execute("preview", new HashMap<String, Object>());
        hear(plugin, "sensor.washer_current_status", "available", "running");
        hear(plugin, "sensor.dryer_current_status", "available", "power_off");
        hear(plugin, "sensor.solar_power", "available", "1200", "unit_of_measurement", "W");
        // One registry read for the cards' own entities; their values' entities are not needed.
        assert host.sent.size() == 1 : host.sent;
        assert host.sent.get(0).equals(map("type", "config/entity_registry/get_entries",
            "entity_ids", Arrays.asList("sensor.washer_current_status", "sensor.dryer_current_status", "sensor.solar_power"))) : host.sent.get(0);
        assert board(plugin).cards.get(0).heading.equals("Home Assistant") : "until Home Assistant names it";
        Map<String, Object> entries = map("sensor.washer_current_status", map("platform", "lg_thinq", "entity_id", "sensor.washer_current_status"),
            "sensor.dryer_current_status", map("platform", "lg_thinq"), "sensor.solar_power", null);
        host.replies.get(0).onResult(true, entries, null);
        // Then each integration's name, once per integration, never manifest/list.
        assert host.sent.size() == 2 && host.sent.get(1).equals(map("type", "manifest/get", "integration", "lg_thinq")) : host.sent;
        host.replies.get(1).onResult(true, map("domain", "lg_thinq", "name", "LG ThinQ"), null);
        assert host.sent.size() == 2 : "solar's entity has no registry entry, so nothing more to ask";
        assert board(plugin).cards.get(0).heading.equals("LG ThinQ") && board(plugin).cards.get(1).heading.equals("LG ThinQ");
        assert board(plugin).cards.get(2).heading.equals("Home Assistant") : "an entity without an integration falls back";
        for (Map<String, Object> m : host.sent) assert !"manifest/list".equals(m.get("type"));

        // Cached: switching the heading away and back reads nothing again.
        plugin.configure(map("activities", rows(washer, dryer, solar)));
        assert board(plugin).cards.get(0).heading.equals("Home Assistant");
        plugin.configure(map("activities", rows(washer, dryer, solar), "heading", "Integration"));
        assert host.sent.size() == 2 && board(plugin).cards.get(0).heading.equals("LG ThinQ");

        // A failed read falls back now, is not repeated during this showing, and is asked again at the next one.
        Map<String, Object> vacuum = activity("Vacuum", "vacuum.rex", "title", "Rex");
        plugin.configure(map("activities", rows(washer, vacuum), "heading", "Integration"));
        assert host.sent.size() == 3 && host.sent.get(2).get("entity_ids").equals(Collections.singletonList("vacuum.rex")) : host.sent;
        host.replies.get(2).onResult(true, map("vacuum.rex", map("platform", "roborock")), null);
        assert host.sent.size() == 4 && host.sent.get(3).get("integration").equals("roborock");
        host.replies.get(3).onResult(false, map("code", "not_found"), "not_found: Integration not found");
        hear(plugin, "vacuum.rex", "available", "cleaning");
        assert host.sent.size() == 4 && board(plugin).cards.get(1).heading.equals("Home Assistant");
        plugin.execute("endPreview", new HashMap<String, Object>());
        plugin.execute("preview", new HashMap<String, Object>());
        assert host.sent.size() == 5 && host.sent.get(4).get("integration").equals("roborock") : "asked again at the next showing";
        // One lookup out at a time: events while it waits send nothing more.
        hear(plugin, "vacuum.rex", "available", "cleaning");
        hear(plugin, "sensor.washer_current_status", "available", "rinsing");
        assert host.sent.size() == 5;
        host.replies.get(4).onResult(true, map("name", "Roborock"), null);
        assert board(plugin).cards.get(1).heading.equals("Roborock");
        // The failure also queued one ask for ten minutes on, for a showing that lasts; by then it is known, so nothing goes.
        assert lookupWaits.size() == 1;
        lookupWaits.remove(0).run();
        assert host.sent.size() == 5 && board(plugin).cards.get(1).heading.equals("Roborock");

        // KS busy: nothing is out, so the next refresh tries again.
        Host crowded = new Host();
        LiveActivitiesPlugin busy = new LiveActivitiesPlugin();
        List<Runnable> busyWaits = new ArrayList<>();
        busy.later = (task, millis) -> busyWaits.add(task);
        crowded.busy = true;
        busy.start(crowded, map("activities", rows(washer), "heading", "Integration"));
        busy.execute("preview", new HashMap<String, Object>());
        assert crowded.sent.isEmpty() && !busyWaits.isEmpty();
        crowded.busy = false;
        // With no event to come, as on a quiet dashboard, the queued ask sends it.
        busyWaits.remove(busyWaits.size() - 1).run();
        assert crowded.sent.size() == 1 && crowded.sent.get(0).get("type").equals("config/entity_registry/get_entries") : crowded.sent;
        // A reply after stop is dropped.
        busy.stop();
        crowded.replies.get(0).onResult(true, map("sensor.washer_current_status", map("platform", "lg_thinq")), null);
        assert crowded.sent.size() == 1;
        // The default heading never reads the registry.
        Host quiet = new Host();
        LiveActivitiesPlugin plainPlugin = new LiveActivitiesPlugin();
        plainPlugin.start(quiet, map("activities", rows(washer)));
        plainPlugin.execute("preview", new HashMap<String, Object>());
        hear(plainPlugin, "sensor.washer_current_status", "available", "running");
        assert quiet.sent.isEmpty();
    }

    static void climateControls() {
        Host host = new Host();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        plugin.clock = Clock.fixed(T0, ZoneOffset.UTC);
        String hall = "Climate:climate.hall";
        plugin.start(host, map("activities", rows(activity("Climate", "climate.hall", "controls", true))));
        host.saverRead.onResult(true, true, null);
        hear(plugin, "climate.hall", "available", "heat", "current_temperature", 21.5, "temperature", 22, "target_temp_step", 0.5,
            "min_temp", 7, "max_temp", 30, "supported_features", 385, "hvac_action", "heating");
        assert host.sent.isEmpty() : "an entity with its own step needs no unit system";
        tap(plugin, hall, "warmer");
        assert host.sent.get(0).toString().contains("service_data={temperature=22.5}") : host.sent;
        assert text(only(plugin).target).equals("22.5°") && only(plugin).note.equals("Sending target 22.5°…");
        host.replies.get(0).onResult(true, map(), null);
        assert text(only(plugin).target).equals("22.5°") && only(plugin).note.equals("Target 22.5° sent") : "the asked-for target shows until the entity reports";
        // Another step builds on it while the entity catches up.
        tap(plugin, hall, "warmer");
        assert host.sent.get(1).toString().contains("temperature=23.0") : host.sent.get(1);
        host.replies.get(1).onResult(true, map(), null);
        hear(plugin, "climate.hall", "available", "heat", "current_temperature", 21.5, "temperature", 23, "target_temp_step", 0.5,
            "min_temp", 7, "max_temp", 30, "supported_features", 385, "hvac_action", "heating");
        assert text(only(plugin).target).equals("23.0°") && only(plugin).actions.toString().equals("[cooler, warmer]");
        // Whatever the entity reports next wins, even when it is not what was asked for, such as a schedule taking over.
        tap(plugin, hall, "warmer");
        host.replies.get(2).onResult(true, map(), null);
        assert text(only(plugin).target).equals("23.5°");
        hear(plugin, "climate.hall", "available", "heat", "current_temperature", 21.5, "temperature", 21, "target_temp_step", 0.5,
            "min_temp", 7, "max_temp", 30, "supported_features", 385, "hvac_action", "idle");
        assert text(only(plugin).target).equals("21.0°") && only(plugin).operating.equals("Idle");

        // Without its own step, the unit system decides: asked once, controls off until it answers.
        Host imperial = new Host();
        LiveActivitiesPlugin us = new LiveActivitiesPlugin();
        us.start(imperial, map("activities", rows(activity("Climate", "climate.den", "controls", true))));
        us.execute("preview", new HashMap<String, Object>());
        hear(us, "climate.den", "available", "cool", "current_temperature", 75, "temperature", 72, "min_temp", 45, "max_temp", 95, "supported_features", 1);
        hear(us, "climate.den", "available", "cool", "current_temperature", 74, "temperature", 72, "min_temp", 45, "max_temp", 95, "supported_features", 1);
        assert imperial.sent.size() == 1 && imperial.sent.get(0).equals(map("type", "get_config")) : imperial.sent;
        assert only(us).actions.toString().equals("[cooler (off), warmer (off)]");
        imperial.replies.get(0).onResult(true, map("unit_system", map("temperature", "°F")), null);
        assert only(us).actions.toString().equals("[cooler, warmer]") && text(only(us).target).equals("72°");
        tap(us, "Climate:climate.den", "cooler");
        assert imperial.sent.get(1).toString().contains("temperature=71.0") : imperial.sent.get(1);
        // Over the dashboard the state stays while an alarm hides the cards: a tap Android queued before that reaches nothing.
        Host dash = new Host();
        dash.alarmSupported = true;
        LiveActivitiesPlugin lobby = new LiveActivitiesPlugin();
        lobby.start(dash, map("activities", rows(activity("Climate", "climate.hall", "controls", true)), "dashboard", true));
        dash.saverRead.onResult(true, false, null);
        dash.alarmRead.onResult(true, map("phase", "idle"), null);
        hear(lobby, "climate.hall", "available", "heat", "current_temperature", 21.5, "temperature", 21, "target_temp_step", 0.5,
            "min_temp", 7, "max_temp", 30, "supported_features", 385, "hvac_action", "idle");
        String warmer = only(lobby).action("warmer").target;
        lobby.onEvent("ks.alarm.state", map("phase", "ringing"));
        lobby.press("Climate:climate.hall", "warmer", warmer);
        assert dash.sent.isEmpty() : dash.sent;
        lobby.onEvent("ks.alarm.state", map("phase", "idle"));
        lobby.press("Climate:climate.hall", "warmer", only(lobby).action("warmer").target);
        assert dash.sent.size() == 1 : "and works again once they show";
        // A failed unit read is tried again at the next showing, not in a loop.
        Host flaky = new Host();
        LiveActivitiesPlugin again = new LiveActivitiesPlugin();
        List<Runnable> waits = new ArrayList<>();
        again.later = (task, millis) -> {
            assert millis == 600_000;
            waits.add(task);
        };
        again.start(flaky, map("activities", rows(activity("Climate", "climate.den", "controls", true))));
        again.execute("preview", new HashMap<String, Object>());
        hear(again, "climate.den", "available", "cool", "temperature", 72, "supported_features", 1);
        flaky.replies.get(0).onResult(false, null, "unknown_error: boom");
        hear(again, "climate.den", "available", "cool", "temperature", 72, "supported_features", 1);
        assert flaky.sent.size() == 1 && waits.size() == 1;
        again.execute("endPreview", new HashMap<String, Object>());
        again.execute("preview", new HashMap<String, Object>());
        hear(again, "climate.den", "available", "cool", "temperature", 72, "supported_features", 1);
        assert flaky.sent.size() == 2;
        // Still following, as over the dashboard: ten minutes after a failure it asks again by itself.
        flaky.replies.get(1).onResult(false, null, "unknown_error: boom");
        assert waits.size() == 1 : "one wait at a time";
        waits.remove(0).run();
        hear(again, "climate.den", "available", "cool", "temperature", 72, "supported_features", 1);
        assert flaky.sent.size() == 3 : flaky.sent;
        // A reply after stop is dropped.
        again.stop();
        flaky.replies.get(1).onResult(true, map("unit_system", map("temperature", "°C")), null);
    }

    /** At night the Clock's colors stand in for the card colors, in place, and come back with the day. */
    static void nightColors() {
        // The read: the Flip card color goes behind the cards, else the night background, else black. Day reads null.
        assert LiveActivitiesPlugin.night(map("night", false, "textColor", 4294901760.0)) == null;
        assert LiveActivitiesPlugin.night(map("night", true)) == null : "no text color, nothing to follow";
        int[] red = LiveActivitiesPlugin.night(map("night", true, "textColor", 4294901760.0, "backgroundColor", 4278190080L, "cardColor", null));
        assert red[0] == 0xFFFF0000 && red[1] == 0xFF000000 : "a large color as a Double keeps its bits";
        int[] flip = LiveActivitiesPlugin.night(map("night", true, "textColor", 0xFFFF0000, "backgroundColor", 0xFF000000, "cardColor", 0xFF220000));
        assert flip[1] == 0xFF220000;
        assert LiveActivitiesPlugin.night(map("night", true, "textColor", 0xFFFF0000))[1] == 0xFF000000;

        Settings.Style own = Settings.parse(map("palette", "Custom", "background", "#112233", "text", "#FFFFFF", "accent", "#FF8800",
            "bar", "Gradient", "barColor", "#488284", "barEnd", "#749C6F", "opacity", 62, "buttonStyle", "Icon only")).style;
        Settings.Style night = own.night(0xFFFF0000, 0xFF220000);
        assert night.night && night.background == 0xFF220000 && night.text == 0xFFFF0000 && night.accent == 0xFFFF0000;
        assert night.secondaryText == 0xB3FF0000 && night.outline == 0x40FF0000 && night.controls == 0x26FF0000;
        assert night.bar.equals("Theme") && night.barColor == null && night.barEnd == null : "the bar takes the night color";
        assert night.opacity == 62 && night.iconOnly : "opacity and button style stay";
        assert !own.night && !night.equals(own);

        // Subscribed before it reads; the read and later events recolor the cards with no rebuild and no Home Assistant traffic.
        Map<String, Object> washer = activity("Appliance", "sensor.washer_current_status", "title", "Washer");
        Host host = new Host();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        plugin.start(host, map("activities", rows(washer), "palette", "Custom", "accent", "#FF8800"));
        assert host.subscriptions.contains("screensaver.appearance") && host.appearanceRead != null;
        host.saverRead.onResult(true, true, null);
        hear(plugin, "sensor.washer_current_status", "available", "running");
        assert !board(plugin).style.night && board(plugin).style.accent == 0xFFFF8800;
        int lines = host.log.size();
        Map<String, Object> dark = map("view", "clock", "night", true, "textColor", 4294901760.0, "backgroundColor", 4278190080.0, "cardColor", null,
            "widgetsHidden", false);
        host.appearanceRead.onResult(true, dark, null);
        assert board(plugin).style.night && board(plugin).style.accent == 0xFFFF0000 && board(plugin).style.background == 0xFF000000;
        assert host.log.size() == lines && host.sent.isEmpty() : "no overlay rebuild, no call";
        plugin.onEvent("ks.screensaver.appearance", map("view", "clock", "night", false, "textColor", 0xFFFFFFFF, "backgroundColor", null));
        assert !board(plugin).style.night && board(plugin).style.accent == 0xFFFF8800 : "day brings the person's colors back";
        plugin.configure(map("activities", rows(washer), "palette", "Custom", "accent", "#00FF00"));
        assert board(plugin).style.accent == 0xFF00FF00;
        plugin.onEvent("ks.screensaver.appearance", dark);
        plugin.configure(map("activities", rows(washer), "palette", "Custom", "accent", "#0000FF"));
        assert board(plugin).style.night && board(plugin).style.accent == 0xFFFF0000 : "a settings change keeps the night colors";

        // A Clock cleared of its widgets at night hides the cards and stops following; Show preview still shows them.
        Map<String, Object> cleared = new HashMap<>(dark);
        cleared.put("widgetsHidden", true);
        plugin.onEvent("ks.screensaver.appearance", cleared);
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty() : host.log;
        plugin.execute("preview", new HashMap<String, Object>());
        assert host.log.get(host.log.size() - 1).equals("show") && board(plugin).style.night : "preview shows, in night colors";
        plugin.execute("endPreview", new HashMap<String, Object>());
        assert host.log.get(host.log.size() - 1).equals("hide");
        plugin.onEvent("ks.screensaver.appearance", map("view", "clock", "night", false, "textColor", 0xFFFFFFFF, "widgetsHidden", false));
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty() : "hidden until KS says it still runs";
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show") && host.entities().contains("sensor.washer_current_status") : "back with the day";

        // Dismissing a cleared Clock: KS clears the view before it says the screensaver ended. The cards stay hidden and
        // follow nothing while KS answers whether it still runs.
        Map<String, Object> gone = map("view", null, "night", false, "textColor", null, "backgroundColor", null, "cardColor", null,
            "widgetsHidden", false);
        plugin.onEvent("ks.screensaver.appearance", cleared);
        int hidden = host.log.size();
        plugin.onEvent("ks.screensaver.appearance", gone);
        assert host.log.size() == hidden && host.entities().isEmpty() : "no show, no subscribe while KS answers: " + host.log;
        host.saverRead.onResult(true, false, null);
        plugin.onEvent("ks.screensaver.state", map("active", false));
        assert host.log.size() == hidden && host.entities().isEmpty();
        // A Dim screensaver has no view either: when KS says it still runs, the cards come back.
        plugin.onEvent("ks.screensaver.state", map("active", true));
        plugin.onEvent("ks.screensaver.appearance", cleared);
        plugin.onEvent("ks.screensaver.appearance", gone);
        assert host.log.get(host.log.size() - 1).equals("hide");
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show") && host.entities().contains("sensor.washer_current_status");
        // The state event is newer than the read: it ends the wait, and the late answer changes nothing.
        plugin.onEvent("ks.screensaver.appearance", cleared);
        plugin.onEvent("ks.screensaver.appearance", gone);
        PluginHost.CommandCallback stale = host.saverRead;
        plugin.onEvent("ks.screensaver.state", map("active", false));
        hidden = host.log.size();
        stale.onResult(true, true, null);
        assert host.log.size() == hidden && host.entities().isEmpty() : "a read sent before the state event loses to it";
        // Two waits in a row: the first answer is older than the state events between them, so only the second counts.
        plugin.onEvent("ks.screensaver.state", map("active", true));
        assert host.log.get(host.log.size() - 1).equals("show") : "the state event ended the wait";
        plugin.onEvent("ks.screensaver.appearance", cleared);
        plugin.onEvent("ks.screensaver.appearance", gone);
        PluginHost.CommandCallback first = host.saverRead;
        plugin.onEvent("ks.screensaver.state", map("active", false));
        plugin.onEvent("ks.screensaver.state", map("active", true));
        plugin.onEvent("ks.screensaver.appearance", cleared);
        plugin.onEvent("ks.screensaver.appearance", gone);
        first.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty() : "the older answer is ignored";
        host.saverRead.onResult(true, false, null);
        assert host.log.get(host.log.size() - 1).equals("hide");
        // With the read turned away (the plugin's own requests fill KS's budget) the cards stay hidden and ask again a
        // second later until KS takes it.
        List<Runnable> retries = new ArrayList<>();
        List<Long> delays = new ArrayList<>();
        plugin.later = (task, millis) -> {
            delays.add(millis);
            retries.add(task);
        };
        plugin.onEvent("ks.screensaver.state", map("active", true));
        plugin.onEvent("ks.screensaver.appearance", cleared);
        host.saverBusy = true;
        plugin.onEvent("ks.screensaver.appearance", gone);
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty() && retries.size() == 1;
        retries.remove(0).run();
        assert retries.size() == 1 && host.log.get(host.log.size() - 1).equals("hide") : "refused again, asks again";
        host.saverBusy = false;
        retries.remove(0).run();
        assert retries.isEmpty() && host.log.get(host.log.size() - 1).equals("hide");
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show") : "the retried answer decides";
        // Home Assistant calls hold the budget for up to 30 seconds: a slot freeing after 30 refusals still gets through,
        // with no screensaver event to help.
        plugin.onEvent("ks.screensaver.appearance", cleared);
        host.saverBusy = true;
        plugin.onEvent("ks.screensaver.appearance", gone);
        for (int i = 0; i < 30; i++) retries.remove(0).run();
        host.saverBusy = false;
        retries.remove(0).run();
        assert retries.isEmpty() && host.log.get(host.log.size() - 1).equals("hide");
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show") : "recovers on its own";
        // After 40 retries a second apart it keeps asking every 30 seconds, for a kiosk that sends no screensaver event.
        plugin.onEvent("ks.screensaver.appearance", cleared);
        host.saverBusy = true;
        delays.clear();
        plugin.onEvent("ks.screensaver.appearance", gone);
        for (int i = 0; i < 41; i++) retries.remove(0).run();
        assert retries.size() == 1 && host.log.get(host.log.size() - 1).equals("hide") : "still asking";
        assert delays.subList(0, 40).stream().allMatch(d -> d == 1_000) && delays.get(40) == 30_000 && delays.get(41) == 30_000 : delays;
        retries.clear();
        host.saverBusy = false;
        plugin.onEvent("ks.screensaver.state", map("active", true));
        assert host.log.get(host.log.size() - 1).equals("show");
        // A retry that a newer event overtook sends nothing.
        plugin.onEvent("ks.screensaver.appearance", cleared);
        host.saverBusy = true;
        plugin.onEvent("ks.screensaver.appearance", gone);
        host.saverBusy = false;
        PluginHost.CommandCallback before = host.saverRead;
        plugin.onEvent("ks.screensaver.state", map("active", true));
        retries.remove(0).run();
        assert host.saverRead == before && retries.isEmpty() : "no read for a decided hold";

        // The blanked screen (Night mode's black screen-off, the screen-off timer) hides the cards too; leaving it for
        // the Clock shows them, and its dismissal waits like a cleared Clock's.
        Map<String, Object> blank = map("view", "blank", "night", false, "textColor", null, "backgroundColor", null, "cardColor", null,
            "widgetsHidden", false);
        plugin.onEvent("ks.screensaver.appearance", blank);
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty() : "no cards on a blanked screen";
        plugin.onEvent("ks.screensaver.appearance", dark);
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty();
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show") && host.entities().contains("sensor.washer_current_status");
        plugin.onEvent("ks.screensaver.appearance", blank);
        hidden = host.log.size();
        plugin.onEvent("ks.screensaver.appearance", gone);
        host.saverRead.onResult(true, false, null);
        plugin.onEvent("ks.screensaver.state", map("active", false));
        assert host.log.size() == hidden && host.entities().isEmpty() : "dismissing a blanked screen shows nothing";

        // Two waits with no state event between them: the first answer is older than the appearance events after it.
        plugin.onEvent("ks.screensaver.state", map("active", true));
        plugin.onEvent("ks.screensaver.appearance", cleared);
        plugin.onEvent("ks.screensaver.appearance", gone);
        PluginHost.CommandCallback earlier = host.saverRead;
        plugin.onEvent("ks.screensaver.appearance", cleared);
        plugin.onEvent("ks.screensaver.appearance", gone);
        earlier.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty() : "the older answer is ignored";
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show") : "the newer answer decides";

        // A late read loses to an event that came after it was sent.
        Host late = new Host();
        LiveActivitiesPlugin second = new LiveActivitiesPlugin();
        second.start(late, map("activities", rows(washer)));
        late.saverRead.onResult(true, true, null);
        second.onEvent("ks.screensaver.appearance", dark);
        late.appearanceRead.onResult(true, map("night", false, "textColor", 0xFFFFFFFF), null);
        assert board(second).style.night : "the later event wins";
        second.stop();
        // A failed read or one after stop changes nothing.
        Host failed = new Host();
        LiveActivitiesPlugin third = new LiveActivitiesPlugin();
        third.start(failed, map("activities", rows(washer)));
        failed.appearanceRead.onResult(false, null, "unknown_command");
        assert !board(third).style.night;
        third.stop();
        failed.appearanceRead.onResult(true, dark, null);
        assert !board(third).style.night : "a read answered after stop is dropped";

        // KS 2026.10.39 and older refuse the event: the plugin starts anyway and keeps its own colors.
        Host older = new Host();
        older.older = true;
        LiveActivitiesPlugin fourth = new LiveActivitiesPlugin();
        fourth.start(older, map("activities", rows(washer)));
        older.saverRead.onResult(true, true, null);
        assert older.appearanceRead == null && !board(fourth).style.night && older.log.contains("show");
    }

    static void nowPlaying() {
        Map<String, Object> washer = activity("Appliance", "sensor.washer_current_status", "title", "Washer");
        Map<String, Object> clock = map("view", "clock", "night", false, "widgetsHidden", false, "nowPlaying", false,
            "nowPlayingShared", false);
        Map<String, Object> player = new HashMap<>(clock);
        player.put("nowPlaying", true);
        Map<String, Object> beside = new HashMap<>(player);
        beside.put("nowPlayingShared", true);

        // Enabled while the player is open: nothing shows and nothing is followed.
        Host host = new Host();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        plugin.start(host, map("activities", rows(washer)));
        host.appearanceRead.onResult(true, player, null);
        host.saverRead.onResult(true, true, null);
        assert !host.log.contains("show") && host.entities().isEmpty() : host.log;

        // The player closes onto the Clock: once KS says the screensaver still runs, the cards show and follow again.
        plugin.onEvent("ks.screensaver.appearance", clock);
        assert !host.log.contains("show") && host.entities().isEmpty() : "hidden until KS answers";
        // A new look before the answer (night starting) keeps the hold and asks again; only the newer answer counts.
        PluginHost.CommandCallback first = host.saverRead;
        Map<String, Object> dusk = new HashMap<>(clock);
        dusk.put("night", true);
        dusk.put("textColor", 0xFFFF0000);
        plugin.onEvent("ks.screensaver.appearance", dusk);
        assert !host.log.contains("show") && host.saverRead != first : "still held, asked again";
        first.onResult(true, true, null);
        assert !host.log.contains("show") : "the older answer is ignored";
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show") && host.entities().contains("sensor.washer_current_status");
        hear(plugin, "sensor.washer_current_status", "available", "running");

        // The player beside the screensaver hides them too, and a repeat changes nothing.
        plugin.onEvent("ks.screensaver.appearance", beside);
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty();
        int hidden = host.log.size();
        plugin.onEvent("ks.screensaver.appearance", player);
        assert host.log.size() == hidden && host.entities().isEmpty();

        // Show preview still shows them over the player; ending it hides them again.
        plugin.execute("preview", new HashMap<String, Object>());
        assert host.log.get(host.log.size() - 1).equals("show") && host.entities().contains("sensor.washer_current_status");
        plugin.execute("endPreview", new HashMap<String, Object>());
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty();

        // The player closing onto a night Clock with its widgets hidden keeps them hidden.
        Map<String, Object> cleared = map("view", "clock", "night", true, "textColor", 0xFFFF0000, "widgetsHidden", true,
            "nowPlaying", false);
        hidden = host.log.size();
        plugin.onEvent("ks.screensaver.appearance", cleared);
        assert host.log.size() == hidden && host.entities().isEmpty();

        // A session that ends from the player clears the view first: hidden while KS answers, and through the end.
        plugin.onEvent("ks.screensaver.appearance", player);
        plugin.onEvent("ks.screensaver.appearance", map("view", null, "night", false, "widgetsHidden", false, "nowPlaying", false));
        assert host.log.size() == hidden && host.entities().isEmpty() : host.log;
        host.saverRead.onResult(true, false, null);
        plugin.onEvent("ks.screensaver.state", map("active", false));
        assert host.log.size() == hidden && host.entities().isEmpty();

        // Playback ending a session KS started for the player: KS drops nowPlaying while the view still shows, then
        // clears the view, then says the screensaver ended. The cards never come back on the way.
        plugin.onEvent("ks.screensaver.state", map("active", true));
        plugin.onEvent("ks.screensaver.appearance", player);
        hidden = host.log.size();
        plugin.onEvent("ks.screensaver.appearance", clock);
        assert host.log.size() == hidden && host.entities().isEmpty() : "no show while KS answers: " + host.log;
        PluginHost.CommandCallback ending = host.saverRead;
        plugin.onEvent("ks.screensaver.appearance", map("view", null, "night", false, "widgetsHidden", false, "nowPlaying", false));
        assert host.log.size() == hidden && host.entities().isEmpty() : "the hold outlasts a second appearance";
        assert host.saverRead != ending : "and asks again";
        ending.onResult(true, true, null);
        assert host.log.size() == hidden && host.entities().isEmpty() : "the older answer is ignored";
        host.saverRead.onResult(true, false, null);
        plugin.onEvent("ks.screensaver.state", map("active", false));
        assert host.log.size() == hidden && host.entities().isEmpty();
        plugin.stop();
    }

    static void viewGoneAndAlarm() {
        Map<String, Object> washer = activity("Appliance", "sensor.washer_current_status", "title", "Washer");
        Map<String, Object> dark = map("view", "clock", "night", true, "textColor", 0xFFFF0000, "backgroundColor", 0xFF000000,
            "widgetsHidden", false, "nowPlaying", false);
        Map<String, Object> gone = map("view", null, "night", false, "widgetsHidden", false, "nowPlaying", false);
        Host host = new Host();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        host.alarmSupported = true;
        plugin.start(host, map("activities", rows(washer)));
        host.alarmRead.onResult(true, map("phase", "idle"), null);
        host.appearanceRead.onResult(true, dark, null);
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show") && board(plugin).style.night;

        // Dismissing a night Clock that shows its widgets: the view goes first, with the night colors. The cards hide
        // then, not after a moment in day colors, and stay hidden through the end.
        plugin.onEvent("ks.screensaver.appearance", gone);
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty() : host.log;
        int hidden = host.log.size();
        host.saverRead.onResult(true, false, null);
        plugin.onEvent("ks.screensaver.state", map("active", false));
        assert host.log.size() == hidden && host.entities().isEmpty();

        // A schedule turning the Clock into Dim drops the view too: KS says the screensaver still runs, so they come back.
        plugin.onEvent("ks.screensaver.state", map("active", true));
        plugin.onEvent("ks.screensaver.appearance", dark);
        plugin.onEvent("ks.screensaver.appearance", gone);
        assert host.log.get(host.log.size() - 1).equals("hide");
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show") && !board(plugin).style.night : "Dim has no night colors";
        int shown = host.log.size();
        plugin.onEvent("ks.screensaver.appearance", gone);
        assert host.log.size() == shown : "no view to lose";

        // An alarm showing on the screensaver hides them, and they come back once KS says it still runs.
        Map<String, Object> clock = map("view", "clock", "night", false, "widgetsHidden", false, "nowPlaying", false);
        plugin.onEvent("ks.screensaver.appearance", clock);
        assert host.log.get(host.log.size() - 1).equals("show") : "a view arriving is no reason to wait";
        plugin.onEvent("ks.alarm.state", map("phase", "ringing"));
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty();
        plugin.onEvent("ks.alarm.state", map("phase", "idle"));
        assert host.log.get(host.log.size() - 1).equals("hide");
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show") && host.entities().contains("sensor.washer_current_status");
        plugin.stop();
    }
    static void kioskAlarms() {
        Host host = new Host();
        host.alarmSupported = true;
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        List<Runnable> retries = new ArrayList<>();
        plugin.later = (task, millis) -> retries.add(task);
        plugin.start(host, map("activities", rows(activity("Appliance", "sensor.washer"))));
        host.saverRead.onResult(false, null, "timeout");
        assert retries.size() == 1;
        retries.remove(0).run();
        host.saverRead.onResult(true, true, null);
        assert host.log.isEmpty() : "keep an already ringing alarm clear before its snapshot arrives";
        assert host.status.equals("Waiting for Kiosk Satellite to report its alarm state.");
        host.alarmRead.onResult(true, map("phase", "ringing"), null);
        assert host.log.isEmpty() : "a ringing startup snapshot suppresses normal cards";
        plugin.execute("preview", Collections.emptyMap());
        assert host.log.contains("show");
        plugin.execute("endPreview", Collections.emptyMap());
        assert host.log.get(host.log.size() - 1).equals("hide");
        plugin.onEvent("ks.alarm.state", map("phase", "snoozed"));
        PluginHost.CommandCallback snooze = host.saverRead;
        plugin.onEvent("ks.alarm.state", map("phase", "sunrise"));
        snooze.onResult(true, true, null);
        int hidden = host.log.size();
        plugin.onEvent("ks.alarm.state", map("phase", "ringing"));
        plugin.onEvent("ks.screensaver.appearance", map("view", "clock"));
        assert host.log.size() == hidden && host.log.get(hidden - 1).equals("hide");
        plugin.onEvent("ks.screensaver.appearance", map("view", "clock", "nowPlaying", true));
        plugin.onEvent("ks.alarm.state", map("phase", "idle"));
        assert host.log.size() == hidden && host.saverRead == snooze : "player still owns the screen";
        plugin.onEvent("ks.screensaver.appearance", map("view", "clock"));
        host.saverRead.onResult(false, null, "timeout");
        assert host.log.size() == hidden && retries.size() == 1;
        retries.remove(0).run();
        host.saverRead.onResult(true, true, null);
        assert host.log.get(host.log.size() - 1).equals("show");
        plugin.stop();

        Host late = new Host();
        late.alarmSupported = true;
        late.alarmBusy = true;
        LiveActivitiesPlugin racing = new LiveActivitiesPlugin();
        racing.later = (task, millis) -> retries.add(task);
        racing.start(late, map("activities", rows(activity("Appliance", "sensor.washer"))));
        assert retries.size() == 1 && late.alarmRead == null;
        late.alarmBusy = false;
        retries.remove(0).run();
        late.alarmRead.onResult(false, null, "timeout");
        assert retries.size() == 1;
        retries.remove(0).run();
        racing.onEvent("ks.alarm.state", map("phase", "sunrise"));
        late.alarmRead.onResult(true, map("phase", "idle"), null);
        racing.onEvent("ks.screensaver.state", map("active", true));
        assert late.log.isEmpty() && retries.isEmpty() : "the older snapshot cannot clear sunrise";
        racing.stop();

        // The alarm ends before the startup screensaver snapshot returns.
        Host releasing = new Host();
        releasing.alarmSupported = true;
        LiveActivitiesPlugin release = new LiveActivitiesPlugin();
        release.start(releasing, map("activities", rows(activity("Appliance", "sensor.washer"))));
        PluginHost.CommandCallback startup = releasing.saverRead;
        releasing.alarmRead.onResult(true, map("phase", "ringing"), null);
        release.onEvent("ks.alarm.state", map("phase", "idle"));
        assert releasing.saverRead != startup : "a fresh read must confirm the alarm's screensaver is still running";
        startup.onResult(true, true, null);
        releasing.saverRead.onResult(true, false, null);
        assert releasing.log.isEmpty() : "the startup snapshot cannot restore the card on the dashboard";
        release.stop();
    }


    static void overDashboard() {
        // Issue #2: with Show over the dashboard on, cards whose Show condition holds show while the screensaver is off,
        // under KS's pages and menu. With none showing, nothing is drawn or takes touches.
        Map<String, Object> dishwasher = activity("Appliance", "sensor.dw", "title", "Dishwasher", "showWhen", "When state is",
            "whenStates", "run");
        Host host = new Host();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        host.alarmSupported = true;
        plugin.start(host, map("activities", rows(dishwasher), "dashboard", true));
        assert host.status.endsWith("Waiting for Kiosk Satellite.") || host.status.startsWith("Waiting for Kiosk Satellite") : host.status;
        host.saverRead.onResult(true, false, null);
        assert host.status.equals("Waiting for Kiosk Satellite to report its alarm state.") : host.status;
        host.alarmRead.onResult(true, map("phase", "idle"), null);
        assert host.entities().contains("sensor.dw") && !host.log.contains("show") : "followed, nothing to show yet: " + host.log;
        assert host.status.endsWith("Waiting for Home Assistant.") : host.status;
        hear(plugin, "sensor.dw", "available", "off");
        assert host.status.endsWith("None meets its Show condition now.") : host.status;
        hear(plugin, "sensor.dw", "available", "run");
        assert host.log.get(host.log.size() - 1).equals("show") && !host.spec.onTop() : "in the dashboard's plane";
        hear(plugin, "sensor.dw", "available", "off");
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().contains("sensor.dw") : "still followed";
        hear(plugin, "sensor.dw", "available", "run");
        assert host.log.get(host.log.size() - 1).equals("show");

        // The screensaver takes over: the same cards over it, and back under KS's pages when it ends.
        plugin.onEvent("ks.screensaver.state", map("active", true));
        assert host.log.get(host.log.size() - 1).equals("show") && host.spec.onTop();
        plugin.onEvent("ks.screensaver.state", map("active", false));
        assert host.log.get(host.log.size() - 1).equals("show") && !host.spec.onTop();

        // A night Clock that clears its widgets hides the cards but keeps the entities followed, and dismissing it (the
        // view goes before the state) neither drops them nor carries the night colors onto the dashboard.
        Map<String, Object> cleared = map("view", "clock", "night", true, "textColor", 0xFFFF0000, "backgroundColor", 0xFF000000,
            "widgetsHidden", true, "nowPlaying", false);
        plugin.onEvent("ks.screensaver.state", map("active", true));
        plugin.onEvent("ks.screensaver.appearance", cleared);
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().contains("sensor.dw");
        plugin.onEvent("ks.screensaver.appearance", map("view", null, "night", false, "widgetsHidden", false, "nowPlaying", false));
        plugin.onEvent("ks.screensaver.appearance", cleared);
        plugin.onEvent("ks.screensaver.state", map("active", false));
        assert host.log.get(host.log.size() - 1).equals("show") && !host.spec.onTop() && host.entities().contains("sensor.dw");
        assert !board(plugin).style.night : "day colors on the dashboard";
        assert board(plugin).cards.size() == 1 : "what the entity said is kept";
        plugin.onEvent("ks.screensaver.appearance", map("view", null, "night", false, "widgetsHidden", false, "nowPlaying", false));

        // Show preview on the dashboard stays on top, over the settings page, and shows every card.
        hear(plugin, "sensor.dw", "available", "off");
        plugin.execute("preview", new HashMap<String, Object>());
        assert host.log.get(host.log.size() - 1).equals("show") && host.spec.onTop();
        plugin.execute("endPreview", new HashMap<String, Object>());
        assert host.log.get(host.log.size() - 1).equals("hide");

        // KS refusing a show over its limit: one retry a second later draws the cards, with no other event to help.
        List<Runnable> retries = new ArrayList<>();
        plugin.later = (task, millis) -> {
            assert millis == 1_000;
            retries.add(task);
        };
        hear(plugin, "sensor.dw", "available", "off");
        host.showBusy = true;
        hear(plugin, "sensor.dw", "available", "run");
        hear(plugin, "sensor.dw", "available", "run");
        assert host.log.get(host.log.size() - 1).equals("hide") && retries.size() == 1 : "refused, one retry queued";
        assert host.status.endsWith("Waiting to show them.") : host.status;
        host.showBusy = false;
        retries.remove(0).run();
        assert host.log.get(host.log.size() - 1).equals("show") && retries.isEmpty();

        // Ending the preview while KS refuses the move under its pages: the top-layer overlay is taken down, not left
        // over the menu, and the retry puts the cards on the dashboard.
        plugin.execute("preview", new HashMap<String, Object>());
        assert host.spec.onTop();
        host.showBusy = true;
        plugin.execute("endPreview", new HashMap<String, Object>());
        assert host.log.get(host.log.size() - 1).equals("hide") && retries.size() == 1 : host.log;
        host.showBusy = false;
        retries.remove(0).run();
        assert host.log.get(host.log.size() - 1).equals("show") && !host.spec.onTop();

        // An alarm's sunrise and ringing hide the dashboard cards too; Snooze brings them back. They stay followed.
        plugin.onEvent("ks.alarm.state", map("phase", "ringing"));
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().contains("sensor.dw");
        assert host.status.endsWith("Hidden during the alarm.") : host.status;
        plugin.onEvent("ks.alarm.state", map("phase", "snoozed"));
        assert host.log.get(host.log.size() - 1).equals("show") && !host.spec.onTop();

        // A busy subscribe's slow retry does not hold back the quick one for a refused show.
        List<Long> delays = new ArrayList<>();
        retries.clear();
        plugin.later = (task, millis) -> {
            delays.add(millis);
            retries.add(task);
        };
        hear(plugin, "sensor.dw", "available", "off");
        host.subscribeRefused = true;
        host.showBusy = true;
        plugin.configure(map("activities", rows(dishwasher, activity("Custom", "sensor.extra")), "dashboard", true));
        hear(plugin, "sensor.dw", "available", "run");
        assert delays.contains(30_000L) && delays.contains(1_000L) : delays;
        host.subscribeRefused = false;
        host.showBusy = false;
        for (Runnable retry : new ArrayList<>(retries)) retry.run();
        assert host.log.get(host.log.size() - 1).equals("show") && host.entities().contains("sensor.extra");
        plugin.configure(map("activities", rows(dishwasher), "dashboard", true));

        // Off, the dashboard gets nothing and nothing is followed.
        hear(plugin, "sensor.dw", "available", "run");
        assert host.log.lastIndexOf("show") > host.log.lastIndexOf("hide") : host.log;
        plugin.configure(map("activities", rows(dishwasher)));
        assert host.log.get(host.log.size() - 1).equals("hide") && host.entities().isEmpty();
        plugin.stop();
    }

    static final long MS = T0.toEpochMilli();

    static Map<String, Object> timer(String id, String name, long remaining, long duration, boolean active, boolean finished,
            String origin, Long endsAt) {
        return map("id", id, "name", name, "remaining", remaining, "duration", duration, "active", active, "finished", finished,
            "origin", origin, "canEdit", true, "endsAt", endsAt);
    }

    static Map<String, Object> timersPayload(Object... timers) {
        return map("canStart", true, "now", MS, "timers", rows(timers));
    }

    static Map<String, Object> timersRow(Object... more) {
        Map<String, Object> row = activity("Timers", "", "controls", true);
        row.putAll(map(more));
        return row;
    }

    static List<String> ids(Cards.Card card) {
        List<String> out = new ArrayList<>();
        for (Cards.Action action : card.actions) out.add(action.id);
        return out;
    }

    static void timerCards() {
        Settings.Activity row = first(timersRow());
        assert row.type.equals(Settings.TIMERS) && row.key.equals("Timers") && row.controls && row.entities().isEmpty();
        // Running: a seconds countdown from endsAt, a bar that fills as it is drawn, Pause and Cancel.
        List<Cards.Timer> list = Cards.timers(timersPayload(timer("a", "Tea", 240, 300, true, false, "", MS + 240_000L),
            timer("b", "", 90, 600, false, false, "Kitchen", null), timer("c", "Pasta", 0, 0, false, true, "", null),
            timer("d", "Zero", 5, 0, true, false, "", MS + 5_000L), map("name", "no id")));
        assert list.size() == 4 : "an entry without an ID drops out";
        Cards.Card running = Cards.timerCard(row, list.get(0), null, null, NOW);
        assert running.key.equals("Timers/a") && running.title.equals("Tea") && running.heading.equals("Kiosk Satellite");
        assert running.headingIcon.equals("mdi:timer-outline") && running.layout.equals(Settings.PROGRESS) && running.live();
        assert text(running.status).equals("Running") && text(running.primary).equals("4:00") : text(running.primary);
        assert running.primary.equals(Cards.Value.countdown(Instant.ofEpochMilli(MS + 240_000L))) && running.primary.seconds;
        assert !running.primary.equals(Cards.Value.until(Instant.ofEpochMilli(MS + 240_000L))) : "seconds is part of equals";
        assert running.progress == null && running.progressEndsAt == MS + 240_000L && running.progressDuration == 300_000L;
        assert ids(running).equals(Arrays.asList("timerPause", "timerCancel")) : ids(running);
        assert running.action("timerPause").target.equals("controlTimer pause a");
        // Live progress: 60 of 300 seconds gone, then later, then clamped at both ends.
        assert Math.abs(running.progressAt(MS) - 0.2) < 1e-9;
        assert Math.abs(running.progressAt(MS + 90_000) - 0.5) < 1e-9;
        assert running.progressAt(MS + 999_999) == 1.0 && running.progressAt(MS - 999_999) == 0.0;
        // Paused, shared: the time left, a fixed bar, the sharing kiosk as heading, Resume and Cancel.
        Cards.Card paused = Cards.timerCard(row, list.get(1), null, null, NOW);
        assert paused.title.equals("Timer") && paused.heading.equals("Kitchen") && text(paused.status).equals("Paused");
        assert text(paused.primary).equals("1:30") && !paused.primary.seconds && paused.progressEndsAt == null;
        assert Math.abs(paused.progress - 0.85) < 1e-9 && paused.progressAt(MS + 999_999) == paused.progress : "a paused bar stays";
        assert ids(paused).equals(Arrays.asList("timerResume", "timerCancel"));
        // Ringing: Done, no bar, Dismiss only.
        Cards.Card ringing = Cards.timerCard(row, list.get(2), null, null, NOW);
        assert text(ringing.status).equals("Ringing") && text(ringing.primary).equals("Done") && ringing.progressAt(MS) == null;
        assert ids(ringing).equals(Collections.singletonList("timerDismiss"));
        // Zero duration: counts down, no bar.
        Cards.Card zero = Cards.timerCard(row, list.get(3), null, null, NOW);
        assert text(zero.primary).equals("0:05") && zero.progressAt(MS) == null;
        // A paused timer longer than its duration (changed since) still fills within 0..1.
        Cards.Card over = Cards.timerCard(row, Cards.timers(timersPayload(timer("e", "", 900, 600, false, false, "", null))).get(0), null, null, NOW);
        assert over.progress == 0.0;
        // Controls off: no buttons.
        Settings.Activity plain = first(timersRow("controls", false));
        assert !plain.controls && Cards.timerCard(plain, list.get(0), null, null, NOW).actions.isEmpty();
        assert Cards.timerCard(plain, list.get(2), null, null, NOW).actions.isEmpty();
        // A press out: its buttons are off and it says so.
        Cards.Card sending = Cards.timerCard(row, list.get(0), new Cards.Pending("timerPause", "pause", null), null, NOW);
        assert !sending.action("timerPause").enabled && sending.note.equals("Sending pause…");

        // Countdown formatting: rounded up to whole seconds, h:mm:ss from an hour, clamped at 0:00.
        assert text(Cards.Value.countdown(T0.plusMillis(1_500))).equals("0:02");
        assert text(Cards.Value.countdown(T0.plusMillis(1_000))).equals("0:01");
        assert text(Cards.Value.countdown(T0.plusMillis(1))).equals("0:01");
        assert text(Cards.Value.countdown(T0)).equals("0:00");
        assert text(Cards.Value.countdown(T0.minusSeconds(30))).equals("0:00");
        assert text(Cards.Value.countdown(T0.plusSeconds(61))).equals("1:01");
        assert text(Cards.Value.countdown(T0.plusSeconds(3_723))).equals("1:02:03");
        assert Cards.clock(36_000).equals("10:00:00") && Cards.clock(-5).equals("0:00");
        // The seconds tick: 40 ms after the countdown's next change, at least 40 ms away, so it cannot spin.
        long ends = MS + 240_300;
        assert ActivityOverlay.secondDelay(ends, MS) == 340 : ActivityOverlay.secondDelay(ends, MS);
        assert ActivityOverlay.secondDelay(ends, MS + 340) == 1_000 : "on its exact target: the next second";
        assert ActivityOverlay.secondDelay(ends, MS + 300) == 40 : "on the change itself: just after it";
        assert ActivityOverlay.secondDelay(ends, MS + 200) == 140 : "just before a change: that change";
        assert ActivityOverlay.secondDelay(ends, MS + 50) == 290;
        for (long t = MS; t < MS + 3_000; t += 7) {
            long d = ActivityOverlay.secondDelay(ends, t);
            assert d >= 40 && d < 1_040 && Math.floorMod(ends - (t + d), 1000L) == 960 : t + " " + d;
        }
        // A running timer without endsAt counts down from the reply's clock instead of reading as paused.
        Cards.Timer noEnd = Cards.timers(timersPayload(timer("n", "", 30, 60, true, false, "", null))).get(0);
        assert Long.valueOf(MS + 30_000L).equals(noEnd.endsAt) : noEnd.endsAt;
        Cards.Card noEndCard = Cards.timerCard(row, noEnd, null, null, NOW);
        assert text(noEndCard.status).equals("Running") && text(noEndCard.primary).equals("0:30") && noEndCard.progressEndsAt != null;
        assert Cards.timers(timersPayload(timer("p", "", 30, 60, false, false, "", null))).get(0).endsAt == null : "paused keeps none";

        // A Vacuum and a Timers row: the timer's action IDs never meet the vacuum's.
        Map<String, Object> rex = activity("Vacuum", "vacuum.rex", "vacuumControls", controls("Pause", "Stop"));
        Settings both = Settings.parse(map("activities", rows(rex, timersRow())));
        Cards.Card vacuum = Cards.card(both.followed.get(0), heard("vacuum.rex", entity("available", "paused", "supported_features", 8192 | 8)),
            null, null, NOW, Locale.US, false, null, "Home Assistant");
        Set<String> vacuumIds = new HashSet<>(ids(vacuum));
        assert vacuumIds.equals(new HashSet<>(Arrays.asList("resume", "stop"))) : vacuumIds;
        for (Cards.Card card : Arrays.asList(running, paused, ringing)) {
            for (String id : ids(card)) assert !vacuumIds.contains(id) && Cards.timerCommand(id).matches("pause|resume|cancel|dismiss") : id;
        }

        // A row switched from Appliance to Timers keeps its saved, now hidden, fields: none of them apply.
        Map<String, Object> switched = activity("Timers", "sensor.washer", "title", "Washer", "icon", "mdi:washing-machine",
            "values", rows(value("Progress", "sensor.washer_progress", "")), "showWhen", "When state is", "whenStates", "run",
            "action", "script.pause_washer", "actionLabel", "Pause", "controls", false);
        Settings stale = Settings.parse(map("activities", rows(switched)));
        Settings.Activity t = stale.followed.get(0);
        assert t.key.equals("Timers") && t.entity.isEmpty() && t.values.isEmpty() && t.action.isEmpty() && t.title.isEmpty();
        assert t.showWhen.equals(Settings.ALWAYS) && stale.entities.isEmpty() && stale.sources().isEmpty() && stale.problems.isEmpty();
        // Timers stay out of the 16: sixteen entities above them still leave the Timers row followed.
        List<Object> many = new ArrayList<>();
        for (int i = 0; i < 16; i++) many.add(activity("Custom", "sensor.s" + i));
        many.add(timersRow());
        Settings full = Settings.parse(map("activities", many));
        assert full.followed.size() == 17 && full.entities.size() == 16 && full.timers != null && full.problems.isEmpty();
        // A second Timers row is left out, with a note.
        Settings twice = Settings.parse(map("activities", rows(timersRow(), timersRow())));
        assert twice.followed.size() == 1 && twice.timers == twice.followed.get(0)
            && twice.problems.equals(Collections.singletonList("A second Timers activity is left out: the first one already shows every timer."));
        // The first enabled one is the one used.
        Settings second = Settings.parse(map("activities", rows(timersRow("enabled", false), timersRow())));
        assert second.timers != null && second.timers.key.equals("Timers#1") && second.problems.isEmpty();
        // The KS wording for a timer control's timeout.
        assert LiveActivitiesPlugin.failure("pause", "timeout: no answer", true).startsWith("No answer from Kiosk Satellite.");
        assert LiveActivitiesPlugin.failure("pause", "timeout: no answer").startsWith("No answer from Home Assistant.");
        assert LiveActivitiesPlugin.failure("pause", "busy", true).equals("Kiosk Satellite is busy. Try again.");
    }

    /** A second session on the same plugin object starts from nothing the first one knew or asked. */
    static void restart() {
        List<Runnable> waits = new ArrayList<>();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        plugin.later = (task, millis) -> waits.add(task);
        Map<String, Object> washer = map("activities", rows(activity("Appliance", "sensor.washer")), "heading", "Integration");
        Host first = new Host();
        first.alarmSupported = true;
        plugin.start(first, washer);
        PluginHost.CommandCallback oldSaver = first.saverRead, oldAppearance = first.appearanceRead;
        first.saverRead = null;
        plugin.onEvent("ks.screensaver.state", map("active", true));
        first.alarmRead.onResult(false, null, "timeout"); // a retry queued for this host
        plugin.onEvent("ks.alarm.state", map("phase", "ringing"));
        plugin.onEvent("ks.screensaver.appearance", map("view", "clock", "night", true, "textColor", 0xFFFF0000, "backgroundColor", 0xFF000000));
        plugin.onEvent("ks.alarm.state", map("phase", "idle"));
        first.saverRead.onResult(true, true, null);
        hear(plugin, "sensor.washer", "available", "run");
        assert first.sent.size() == 1 && board(plugin).style.night : "a registry lookup out, night colors on";
        plugin.onEvent("ks.alarm.state", map("phase", "ringing"));
        plugin.stop();
        first.revoked = true;

        // KS without alarm events this time, and no Night colors.
        Host second = new Host();
        plugin.start(second, washer);
        oldSaver.onResult(true, true, null);
        oldAppearance.onResult(true, map("view", "clock", "night", true, "textColor", 0xFFFF0000, "backgroundColor", 0xFF000000), null);
        assert !second.log.contains("show") : "an answer to the last session's read: " + second.log;
        assert waits.size() == 1;
        waits.clear(); // the old alarm retry; this session has no alarm to read, so see below
        second.saverRead.onResult(true, true, null);
        assert second.log.contains("show") : "no alarm left over from the last session: " + second.log;
        hear(plugin, "sensor.washer", "available", "run");
        assert !board(plugin).style.night : "no night colors left over";
        assert second.sent.size() == 1 && "config/entity_registry/get_entries".equals(second.sent.get(0).get("type"))
            : "a lookup out at stop does not block this session's: " + second.sent;
        plugin.stop();

        // Answers to reads the last session made, before any event bumped their revisions, lose to the new session.
        Host quiet = new Host();
        plugin.start(quiet, washer);
        PluginHost.CommandCallback quietSaver = quiet.saverRead, quietAppearance = quiet.appearanceRead;
        plugin.stop();
        Host fresh = new Host();
        plugin.start(fresh, washer);
        quietSaver.onResult(true, true, null);
        quietAppearance.onResult(true, map("view", "clock", "night", true, "textColor", 0xFFFF0000, "backgroundColor", 0xFF000000), null);
        assert !fresh.log.contains("show") : "the last session's screensaver read won: " + fresh.log;
        fresh.saverRead.onResult(true, true, null);
        hear(plugin, "sensor.washer", "available", "run");
        assert fresh.log.contains("show") && !board(plugin).style.night : "the last session's appearance read won";
        plugin.stop();

        // An alarm retry queued for the last session's host leaves it alone while this session reads its own.
        Host old = new Host();
        old.alarmSupported = true;
        plugin.start(old, washer);
        old.alarmRead.onResult(false, null, "timeout");
        plugin.stop();
        old.revoked = true;
        Host next = new Host();
        next.alarmSupported = true;
        plugin.start(next, washer);
        int asked = old.alarmReads;
        try {
            waits.remove(0).run();
        } catch (RuntimeException escaped) {
            throw new AssertionError("escaped the main thread: " + escaped);
        }
        assert old.alarmReads == asked && waits.isEmpty() : "asked the last session's host again";
        plugin.stop();

        // Revoked just before stop: the alarm retry on the main thread swallows the throw.
        Host revoking = new Host();
        revoking.alarmSupported = true;
        plugin.start(revoking, washer);
        revoking.alarmRead.onResult(false, null, "timeout");
        revoking.revoked = true;
        try {
            waits.remove(0).run();
        } catch (RuntimeException escaped) {
            throw new AssertionError("escaped the main thread: " + escaped);
        }
        assert revoking.alarmReads == 2;
        plugin.stop();
    }

    static void kioskTimers() {
        // A Timers-only setup over the screensaver: no entity followed, cards from getTimers, controls through controlTimer.
        Host host = new Host();
        LiveActivitiesPlugin plugin = new LiveActivitiesPlugin();
        plugin.clock = Clock.fixed(T0, DENVER);
        List<Runnable> waits = new ArrayList<>();
        List<Long> delays = new ArrayList<>();
        plugin.later = (task, millis) -> {
            waits.add(task);
            delays.add(millis);
        };
        Map<String, Object> switched = timersRow("entity", "sensor.washer", "values", rows(value("Progress", "sensor.washer_progress", "")),
            "action", "script.pause_washer");
        plugin.start(host, map("activities", rows(switched)));
        assert host.subscriptions.contains("timers.state") && host.timersRead != null && host.entities().isEmpty() : host.subscriptions;
        host.saverRead.onResult(true, true, null);
        assert host.entities().isEmpty() && host.entityLog().isEmpty() : "no ha.entity. subscription for Timers: " + host.log;
        assert host.status.equals("1 activity. 0 showing now. Waiting for Kiosk Satellite's timers.") : host.status;

        // A failed read retries 1, 2, 4 seconds apart, and never reads as an older KS.
        host.timersRead.onResult(false, null, "timeout");
        assert delays.equals(Collections.singletonList(1_000L)) && !host.status.contains("2026.12.11") : delays + " " + host.status;
        waits.remove(0).run();
        assert host.timersReads == 2;
        host.timersReadBusy = true;
        host.timersRead.onResult(false, null, "failed");
        waits.remove(0).run();
        assert delays.equals(Arrays.asList(1_000L, 2_000L, 4_000L)) : delays;
        host.timersReadBusy = false;
        waits.remove(0).run();
        assert host.timersReads == 3;
        PluginHost.CommandCallback older = host.timersRead;
        // Once an event has said, a retry still queued does not read again.
        older.onResult(false, null, "timeout");
        plugin.onEvent("ks.timers.state", timersPayload());
        waits.remove(0).run();
        assert host.timersReads == 3 && waits.isEmpty();
        PluginHost.CommandCallback stale = host.timersRead;

        // An event wins over the read still out.
        plugin.onEvent("ks.timers.state", timersPayload(timer("t1", "Tea", 240, 300, true, false, "", MS + 240_000L),
            timer("t2", "", 90, 600, false, false, "Kitchen", null)));
        stale.onResult(true, timersPayload(), null);
        assert board(plugin).cards.size() == 2 && board(plugin).cards.get(0).key.equals("Timers/t1") : "the older read lost";
        assert host.status.equals("1 activity. 2 showing now.") : host.status;
        assert waits.isEmpty();

        // Pause, with the composite key: one controlTimer for that timer.
        tap(plugin, "Timers/t1", "timerPause");
        assert host.controls.size() == 1 && host.controls.get(0).equals(map("id", "t1", "action", "pause")) : host.controls;
        assert "Sending pause…".equals(board(plugin).cards.get(0).note) && !board(plugin).cards.get(0).action("timerCancel").enabled;
        tap(plugin, "Timers/t1", "timerCancel");
        assert host.controls.size() == 1 : "one press at a time per card";
        // The other card's buttons still work.
        tap(plugin, "Timers/t2", "timerResume");
        assert host.controls.size() == 2 && host.controls.get(1).equals(map("id", "t2", "action", "resume"));
        host.controlReplies.get(0).onResult(true, null, null);
        assert "Pause sent".equals(board(plugin).cards.get(0).note);
        // A stale tap: a button drawn for another action, a timer KS no longer shows, or a key with no row.
        plugin.press("Timers/t1", "timerPause", "controlTimer pause other");
        plugin.press("Timers/gone", "timerPause", "controlTimer pause gone");
        plugin.press("Nope/t1", "timerPause", "controlTimer pause t1");
        assert host.controls.size() == 2;

        // A settings change keeps the timer cards' entries; a timer that went takes its own with it.
        plugin.configure(map("activities", rows(switched, activity("Custom", "sensor.extra"))));
        assert "Sending resume…".equals(board(plugin).cards.get(1).note) : "kept across configure";
        assert host.subscriptions.contains("timers.state") && host.count("show") == 1;
        plugin.onEvent("ks.timers.state", timersPayload(timer("t1", "Tea", 200, 300, false, false, "", null)));
        PluginHost.CommandCallback late = host.controlReplies.get(1);
        late.onResult(false, null, "no such timer");
        assert board(plugin).cards.size() == 1 && "Pause sent".equals(board(plugin).cards.get(0).note) : "t2's entry is gone";
        plugin.onEvent("ks.timers.state", timersPayload(timer("t1", "Tea", 200, 300, false, false, "", null),
            timer("t2", "", 90, 600, false, false, "Kitchen", null)));
        assert board(plugin).cards.get(1).note == null : "no note left over from the timer that went";
        plugin.onEvent("ks.timers.state", timersPayload(timer("t1", "Tea", 200, 300, false, false, "", null)));
        plugin.onEvent("ks.timers.state", timersPayload(timer("t1", "Tea", 200, 300, true, false, "", MS + 200_000L)));
        tap(plugin, "Timers/t1", "timerPause");
        host.controlReplies.get(2).onResult(false, null, "timeout: no answer");
        assert String.valueOf(board(plugin).cards.get(0).note).startsWith("No answer from Kiosk Satellite.") && board(plugin).cards.get(0).noteError;
        // KS busy: nothing went out; the card says so.
        host.controlBusy = true;
        plugin.onEvent("ks.timers.state", timersPayload(timer("t1", "Tea", 0, 0, false, true, "", null)));
        tap(plugin, "Timers/t1", "timerDismiss");
        assert host.controls.size() == 3 && "Kiosk Satellite is busy. Try again.".equals(board(plugin).cards.get(0).note);
        host.controlBusy = false;
        tap(plugin, "Timers/t1", "timerDismiss");
        assert host.controls.get(3).equals(map("id", "t1", "action", "dismiss"));
        host.controlReplies.get(3).onResult(true, null, null);
        assert "Dismiss sent".equals(board(plugin).cards.get(0).note);
        plugin.onEvent("ks.timers.state", timersPayload());
        plugin.onEvent("ks.timers.state", timersPayload(timer("t1", "Tea", 0, 0, false, true, "", null)));
        assert board(plugin).cards.get(0).note == null : "the note went with its timer";
        plugin.onEvent("ks.timers.state", timersPayload());
        assert board(plugin).cards.isEmpty() && host.status.endsWith("No timers running.") : host.status;

        // Hidden cards take no press: stale taps queued before the overlay went.
        plugin.onEvent("ks.timers.state", timersPayload(timer("t3", "", 60, 60, true, false, "", MS + 60_000L)));
        plugin.onEvent("ks.screensaver.state", map("active", false));
        tap(plugin, "Timers/t3", "timerPause");
        assert host.controls.size() == 4;

        // Turning Timers off lets go of the event; a late event is ignored; back on reads afresh.
        plugin.configure(map("activities", rows(activity("Custom", "sensor.extra"))));
        assert !host.subscriptions.contains("timers.state") && host.log.contains("-timers.state");
        plugin.onEvent("ks.timers.state", timersPayload(timer("t4", "", 60, 60, true, false, "", MS + 60_000L)));
        plugin.configure(map("activities", rows(switched)));
        assert host.subscriptions.contains("timers.state") && host.timersReads == 4 && board(plugin).cards.isEmpty() : "nothing kept";
        // A read retry from before Timers went off and on again reads nothing: the new watch has its own read.
        waits.clear();
        host.timersRead.onResult(false, null, "timeout");
        assert waits.size() == 1;
        plugin.configure(map("activities", rows(activity("Custom", "sensor.extra"))));
        plugin.configure(map("activities", rows(switched)));
        assert host.timersReads == 5;
        waits.remove(0).run();
        assert host.timersReads == 5 && waits.isEmpty() : "the old retry read again";

        // stop() does not unsubscribe: the host is revoked by then. A read answering after it changes nothing.
        int unsubscribes = Collections.frequency(host.log, "-timers.state");
        PluginHost.CommandCallback afterStop = host.timersRead;
        plugin.stop();
        afterStop.onResult(true, timersPayload(timer("t5", "", 60, 60, true, false, "", MS + 60_000L)), null);
        assert Collections.frequency(host.log, "-timers.state") == unsubscribes && board(plugin).cards.isEmpty();

        // start() again starts fresh: subscribes and reads once more, and a press left out at stop holds nothing back.
        Host again = new Host();
        plugin.start(again, map("activities", rows(switched)));
        assert again.subscriptions.contains("timers.state") && again.timersReads == 1;
        again.saverRead.onResult(true, true, null);
        plugin.onEvent("ks.timers.state", timersPayload(timer("t6", "", 60, 60, true, false, "", MS + 60_000L)));
        tap(plugin, "Timers/t6", "timerPause");
        assert again.controls.size() == 1;
        plugin.stop();
        Host third = new Host();
        plugin.start(third, map("activities", rows(switched)));
        third.saverRead.onResult(true, true, null);
        plugin.onEvent("ks.timers.state", timersPayload(timer("t6", "", 60, 60, true, false, "", MS + 60_000L)));
        assert board(plugin).cards.get(0).action("timerPause").enabled && board(plugin).cards.get(0).note == null : "pending from the last session";
        assert third.log.indexOf("show") == 0 : "shown starts over: the new host gets the overlay, and no hide first: " + third.log;
        tap(plugin, "Timers/t6", "timerPause");
        assert third.controls.size() == 1;
        plugin.stop();

        // Older KS: the refused subscription is the only sign. A non-fatal note; the counts stay.
        Host old = new Host();
        old.timersOlder = true;
        LiveActivitiesPlugin oldPlugin = new LiveActivitiesPlugin();
        oldPlugin.later = (task, millis) -> waits.add(task);
        oldPlugin.start(old, map("activities", rows(timersRow(), activity("Custom", "sensor.extra"))));
        old.saverRead.onResult(true, true, null);
        assert !old.statusError && old.status.equals("2 activities. 0 showing now. Timers need Kiosk Satellite 2026.12.11 or later.") : old.status;
        assert old.timersRead == null && waits.isEmpty();
        oldPlugin.stop();

        // A busy subscribe is tried again later, not taken as an older KS.
        Host busy = new Host();
        busy.timersBusy = true;
        LiveActivitiesPlugin busyPlugin = new LiveActivitiesPlugin();
        delays.clear();
        busyPlugin.later = (task, millis) -> {
            waits.add(task);
            delays.add(millis);
        };
        busyPlugin.start(busy, map("activities", rows(timersRow())));
        assert waits.size() == 1 && delays.get(0) == 1_000L && busy.timersRead == null;
        busyPlugin.configure(map("activities", rows(timersRow()), "maxCards", 2));
        assert waits.size() == 1 : "configure does not stack another subscribe retry";
        // Timers off and on again while that retry waits: on subscribes at once, and the old retry does nothing.
        busy.timersBusy = false;
        busyPlugin.configure(map("activities", rows(activity("Custom", "sensor.extra"))));
        busyPlugin.configure(map("activities", rows(timersRow())));
        assert busy.subscriptions.contains("timers.state") && busy.timersReads == 1 : "back on waits for the old retry";
        waits.remove(0).run();
        assert busy.timersReads == 1 : "the old retry is a no-op";
        busyPlugin.stop();

        // Timers only with Show over the dashboard: nothing waits on Home Assistant, and no Show condition is claimed.
        Host dash = new Host();
        LiveActivitiesPlugin dashPlugin = new LiveActivitiesPlugin();
        dashPlugin.start(dash, map("activities", rows(timersRow()), "dashboard", true));
        dash.saverRead.onResult(true, false, null);
        assert dash.status.equals("1 activity. Waiting for Kiosk Satellite's timers.") : dash.status;
        dash.timersRead.onResult(true, timersPayload(), null);
        assert dash.status.equals("1 activity. No timers running.") && !dash.log.contains("show") : dash.status;
        dashPlugin.onEvent("ks.timers.state", timersPayload(timer("d1", "", 60, 60, true, false, "", MS + 60_000L)));
        assert dash.log.contains("show") && !dash.spec.onTop() && dash.status.equals("1 activity. 1 showing now.") : dash.status;
        dashPlugin.stop();
        // And without it, the cards wait for the screensaver.
        Host saver = new Host();
        LiveActivitiesPlugin saverPlugin = new LiveActivitiesPlugin();
        saverPlugin.start(saver, map("activities", rows(timersRow())));
        saver.saverRead.onResult(true, false, null);
        saver.timersRead.onResult(true, timersPayload(timer("s1", "", 60, 60, true, false, "", MS + 60_000L)), null);
        assert !saver.log.contains("show") && saver.status.equals("1 activity. They show with the screensaver.") : saver.status;
        saverPlugin.stop();
    }
}
