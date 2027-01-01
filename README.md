# Live Activities

![A washer card on a Portal: the Home-Assistant source and a green Live label on top, the washer icon with Washer and Running on the left, 48m left and Cycle 53m on the right, and a progress bar along the bottom](docs/screenshot.png) ![A vacuum card on a Portal: the Home Assistant heading and a green Live label on top, Upstairs Vacuum and Cleaning on the left, Library and Battery 90% on the right, a progress bar, and Stop, Dock and Locate buttons along the bottom](docs/screenshot-vacuum.png)

A [Kiosk Satellite](https://github.com/jxlarrea/kiosk-satellite) plugin that shows Home Assistant activities as native cards over the screensaver, Immich photos included. Use it for a dishwasher or washer cycle, a robot vacuum, a thermostat, EV charging, solar production, someone's travel time or any other entity, and for the kiosk's own timers.

Home Assistant owns the state and every calculation. The plugin shows the entities and attributes you pick. It does not detect appliances, predict arrival times or run automations.

> [!NOTE]
> This plugin was created with assistance from AI (Claude Code). Every change is tested and reviewed. See [Tested devices](#tested-devices) for the hardware it has run on.

## Installation

### Community Plugins (Recommended)

Live Activities is listed in [Community Plugins](https://kiosksatellite.com/plugins/). Use the button below to open it in your Kiosk Satellite and install it.

[![Install in Kiosk Satellite](https://kiosksatellite.com/img/badges/plugin-add.svg)](https://kiosksatellite.com/redirect/plugin/?repository=jtscott/ks-live-activities)

Or search for `Live Activities` in **Settings > Plugin Manager > Browse plugins** in Kiosk Satellite.

### Manual

1. Open **Settings > Plugin Manager** in Kiosk Satellite and turn on **Enable Plugins**.
2. Choose **Add plugin**, paste `https://github.com/jtscott/ks-live-activities` and choose **Preview**.
3. Review the plugin and choose **Trust and install**.

Then enable it, open its settings and add an activity under **Activities**. [Examples](#examples) has complete setups for a washer, a vacuum, a thermostat and more.

## Support

If this plugin is useful to you, you can support its development here:

[![Sponsor on GitHub](https://img.shields.io/badge/Sponsor-GitHub-EA4AAA?logo=githubsponsors&logoColor=white)](https://github.com/sponsors/jtscott) [![Donate with PayPal](https://img.shields.io/badge/Donate-PayPal-00457C?logo=paypal&logoColor=white)](https://www.paypal.com/donate/?hosted_button_id=N34GTJYSF8WDW)

## Requirements

**Kiosk Satellite 2026.11.12 or later.** Version 0.2.1 is the last that works with Kiosk Satellite before 2026.11.12. The plugin uses:

| Feature | Since |
| --- | --- |
| Entity state subscriptions (`host.read`, `ha.entity.*`) | 2026.9.42 |
| Native overlays with insets and offsets, `KsTheme.icon`, list settings, `visibleWhen` and `required` | 2026.10.23 |
| Home Assistant calls (`ha`), for controls and the unit system | 2026.10.25 |
| Settings page buttons (Show preview, Hide preview), overlays that follow **Scale UI** | 2026.10.30 |
| Hidden entities in the entity pickers (`includeHidden`) | 2026.10.41 |
| The Clock screensaver's Night colors (`screensaver.appearance`) | 2026.11.1 |
| Whether Now Playing is on screen (`nowPlaying` in `screensaver.appearance`) | 2026.11.10 |
| Taps on the cards that leave the screensaver up; before, a tap on a card or its buttons dismissed the screensaver and the cards with it | 2026.11.12 |
| The kiosk's timers for a **Timers** activity (`timers.state`, `getTimers`, and `controlTimer` with `host.control`) | 2026.12.11 |

The minimum is 2026.11.12. Automatic hiding during sunrise and ringing is available on 2026.11.30 and later. On a release before 2026.12.11 a Timers activity shows no cards, and the plugin's status says it needs 2026.12.11; the other activities work as before.

The manifest sets `minAppVersion`, so Kiosk Satellite 2026.10.40 and later refuse to install or update the plugin on an older release and name both versions; 2026.10.39 and older ignore the field. X, Y, Empty at and Full at are typed number fields from 2026.10.35 and sliders before. Material Design Icons with a number in their name, such as `mdi:battery-80`, draw from 2026.10.35. Kiosk Satellite must have its Home Assistant URL and token set.

## Tested devices

| Model | Codename | Android | Supported firmware fingerprint | Kernel | Status |
| --- | --- | --- | --- | --- | --- |
| Meta Portal 10-inch (2nd generation) | omni | 10 | `Facebook/omni_prod/omni:10/QKQ1.210213.001/3051355900018050:user/prod-keys` | 4.9.227-perf+ | Tested |

Running it on something else? Open an issue or a pull request with your device's row. With ADB connected, this prints the codename, Android version, firmware fingerprint and kernel:

```sh
adb shell 'getprop ro.product.device; getprop ro.build.version.release; getprop ro.build.fingerprint; uname -r'
```

## How it works

- **It follows only what the cards read, and only while they can show.** When the screensaver or the preview starts, the plugin subscribes to the entities its activities use through Kiosk Satellite's own Home Assistant connection. Kiosk Satellite sends each one's state at once and then every change, attribute changes included. When both end, the plugin lets go of all of them. An idle kiosk follows nothing, unless **Show over the dashboard** is on: then the entities stay followed while it is on, even when no card shows.
- **Changing settings touches Home Assistant only when the entities change.** A new title, icon, layout, heading, color, position or size redraws the cards. The one exception is the Integration heading, which reads each card entity's integration once and keeps it. Adding or removing an entity subscribes or unsubscribes just that one. Each change restarts Kiosk Satellite's shared entity connection, so the plugin makes them in one batch.
- **16 entities in all.** Kiosk Satellite follows at most 16 entities for one plugin. Activities count in list order, and one that would pass 16 is left out whole and named in the plugin's status. A Timers activity reads no entity and does not count.
- **Timers come from Kiosk Satellite itself.** While a Timers activity is on, the plugin follows `timers.state` and reads `getTimers` once, whether or not the cards show, since that touches no Home Assistant connection. A failed read is tried again after 1, 2, 4 and up to 30 seconds. A running timer counts down each second from the end time Kiosk Satellite gives, on the kiosk's own clock; only its countdown and bar change in place, so a tap is never lost to it.
- **One overlay, updated in place.** The cards are one native overlay drawn with `onTop(true)`, so they sit over the screensaver. Over the dashboard it is drawn in the dashboard's plane instead, under Kiosk Satellite's pages, views and Quick Controls (the menu on releases before 2026.12.27). Kiosk Satellite builds an overlay's view slowly on low-power panels, so the cards change inside it instead of replacing it. While a finger is on the cards, updates wait and are drawn when it lifts, so a value changing mid-tap never cancels the tap. Back leaves the overlay alone.
- **Taps.** Tap a card button to use it or **+N more** to see additional cards. Taps outside the stack follow KS’s screensaver dismissal settings. With **Only allowed users dismiss it** enabled, an outside tap leaves the screensaver up.

### What a card shows

- **Top left:** the Home Assistant icon and the **Heading**: `Home Assistant` by default, or the integration, the entity's name or your own text. A timer card shows a timer icon and `Kiosk Satellite`, or the name of the kiosk that shares the timer, whatever **Heading** says.
- **Top right:** the connection, from what Kiosk Satellite reports for the card's entities:
  - **Live**: Home Assistant is connected and reporting. A paused appliance is still Live, and a sensor that has not changed in hours is still Live.
  - **Connecting**: the first state has not arrived yet.
  - **Reconnecting**: the connection dropped after the card showed data. The card keeps its last values, dimmed, and turns its buttons off. Kiosk Satellite reconnects on its own.
  - **Unavailable**: Kiosk Satellite has no Home Assistant set up, or never reached it.
- **Main:** the icon, title and status on the left, a primary value and an optional labelled secondary value, such as `Battery 80%`, on the right.
- **Middle:** a progress bar, or large current and target values with what the device is doing between them.
- **Bottom:** the card's buttons. The row is left out when there are none.
- **Notes:** "Sending Pause…", "Pause sent", "Pause failed: …" under the buttons.

Values are Home Assistant's own. `unknown`, `unavailable`, a missing entity (`Not found`), a missing attribute (`—`) and a non-numeric progress value each show as such: never as 0, done or off, and an unknown progress shows no bar. A finish time in the future counts down (`1h 4m`, rounded up to the minute). One in the past shows as a time, never as "done". A duration sensor shows as `1h 4m`. Numbers use the kiosk's language for the decimal separator.

Cards keep the order of the list and never rearrange themselves by value. **Maximum cards** sets how many show; a `+N more` button counts the rest, along with any the screen is too short for. A card that does not fit whole is left out rather than cut off; when not even one fits, `+N more` is all that shows. Tap it to open every card in a list that scrolls within the screen, with their values and buttons, and tap **Show fewer** at its end to close it. The list closes by itself when the screensaver and preview end.

## Setting up an activity

| Field | Notes |
| --- | --- |
| Type | **Appliance**, **Vacuum**, **Climate**, **Custom** or **Timers**. A starting point, see below. Timers hides every field but Enabled and Controls |
| Entity | The main entity. Its state is the status unless **Values** sets one. This picker, and those for value, condition and action entities, list hidden entities too, so a sensor hidden from dashboards can still drive a card |
| Enabled | Off keeps the activity but shows and follows nothing for it |
| Title, Icon | Empty uses the entity's name and icon, then the type's icon |
| Layout | **Automatic**, **Status**, **Progress** or **Current/target**. Automatic picks Current/target for Climate, Progress when a Progress value is set, otherwise Status |
| Values | Up to 6 rows. Each shows one entity's state or one of its attributes as the **Primary value**, **Secondary value** (with a **Label**), **Progress** (with **Empty at** and **Full at**), **Status**, **Current** or **Target**. An empty entity reads the activity's own. **Unit** names the unit of an attribute; a state brings its own |
| Show | **Always**, **When state is** or **When state is not**, with a **Condition entity** (empty: the activity's entity) and its **States**, comma separated, as Developer Tools > States shows them. `unknown` and `unavailable` show a card only when listed under When state is; When state is not always hides them, so `When state is not: off` hides a card whose entity drops out. A card whose condition entity has not reported yet stays hidden |
| Controls | Vacuum: a list of the buttons to show, in your order. Climate: a switch for Cooler and Warmer. Timers: a switch for the timer buttons. See [Controls](#controls) |
| Action, Action label | Appliance and Custom. A `script`, `button` or `input_button` the card can run |

The types:

- **Appliance:** a progress layout once you add a Progress value. Pair it with its status sensor and add time left, progress and anything else under Values.
- **Vacuum:** the vacuum's state as its status (Cleaning, Paused, Docked, Returning). Home Assistant no longer puts the battery on the vacuum, so add its battery sensor as a Secondary value labelled Battery.
- **Climate:** current temperature and target from the thermostat's attributes, the HVAC mode under the title (`Heat mode`) and its action (`Heating`, `Idle`) between the values. A heat/cool range shows as `20.0° – 24.0°`.
- **Custom:** any entity, with whatever Values you give it.
- **Timers:** one card per timer the kiosk shows, its own voice timers and the ones other kiosks share with it under **Settings > Timers**, ringing ones first, in Kiosk Satellite's order. The title is the timer's name, or `Timer`. The status is `Running`, `Paused` or `Ringing`; on the right, a running timer counts down (`4:05`, `1:02:03`), a paused one shows the time left and a ringing one says `Done`. The bar fills as the timer runs and is left out while it rings. Timer cards count toward **Maximum cards**. Only the first Timers activity is used; a second is left out and named in the plugin's status. The status adds `Waiting for Kiosk Satellite's timers.` until the first answer and `No timers running.` when there are none.

### Controls

Each press sends one Home Assistant call. Nothing is sent again on its own, also after a timeout, since the first call may still have worked. While a call is out, that card's buttons are off and it says "Sending…". Buttons are off while the card is not Live.

- **Vacuum:** add the buttons you want under **Controls**; they show in that order, each only when the vacuum supports it and it applies right now:
  - **Pause** while cleaning, and **Resume** in its place while paused (Resume needs the vacuum to support starting).
  - **Dock** while cleaning, paused, idle or in error.
  - **Locate** in any state Home Assistant can reach it, docked included.
  - **Start** from the dock or idle.
  - **Stop** while cleaning, paused or returning.

  With no Controls rows, or none the vacuum supports, the card has no buttons.
- **Climate:** **Cooler** and **Warmer** move the target one step, within `min_temp` and `max_temp`, if the thermostat supports a target temperature and is not off. The step is the thermostat's `target_temp_step`, or Home Assistant's default for its unit system: 0.5 °C or 1 °F, read once with `get_config`. A second step builds on the target still on its way. Ranges are not adjustable in this version.
- **Timers:** with **Controls** on, **Pause** and **Cancel** while a timer runs, **Resume** and **Cancel** while it is paused, and **Dismiss** while it rings. Each sends one `controlTimer` to Kiosk Satellite, which changes a shared timer on the kiosk that owns it. A timeout says "No answer from Kiosk Satellite", and a timer that went in the meantime takes its buttons and notes with it.
- **Appliance and Custom:** one button that runs the **Action**: `script.turn_on`, which returns at once, or `button.press`. Not every appliance can pause or stop from Home Assistant; offer what yours can through a script or button.

## Examples

Entity names below are examples: use your own.

**Washer (LG ThinQ), as in the screenshot.** Type Appliance, Entity `sensor.washer_current_status`, Title Washer, Show When state is not `power_off, initial, display_loadsize, end`. LG washers can stay at `end` for hours with the times cleared, so the card leaves when the cycle ends rather than when the washer powers off. Values:

| Show as | Entity | Label |
| --- | --- | --- |
| Primary value | `sensor.washer_remaining_time` | |
| Secondary value | `sensor.washer_total_time` | Cycle |
| Progress | `sensor.washer_progress` | |

LG ThinQ gives a finish time and a program length but no progress for this washer, and the plugin computes nothing itself, so the bar comes from a Template sensor helper in Home Assistant (Settings > Devices & services > Helpers > Create helper > Template > Sensor), with unit `%`:

- State: `{%- set finish = as_datetime(states('sensor.washer_remaining_time'), none) -%}{%- set total = states('sensor.washer_total_time') | float(0) -%}{%- if finish is not none and total > 0 -%}{{ ([0, [100, 100 * (1 - (finish - now()).total_seconds() / 60 / total)] | min] | max) | round(0) }}{%- else -%}{{ none }}{%- endif -%}`
- Availability (under Advanced options): `{{ has_value('sensor.washer_remaining_time') and states('sensor.washer_total_time') | float(0) > 0 }}`

While the washer is off it is unavailable, so the card shows no bar rather than 0%.

**Dishwasher (Home Connect).** Type Appliance, Entity `sensor.dishwasher_operation_state`, Title Dishwasher, Show When state is `run, pause`. Values:

| Show as | Entity | Label |
| --- | --- | --- |
| Progress | `sensor.dishwasher_program_progress` | |
| Primary value | `sensor.dishwasher_remaining_program_time` | |
| Status | `select.dishwasher_active_program` | |
| Secondary value | `binary_sensor.dishwasher_door` | Door |

Optional Action `script.dishwasher_pause` with Action label Pause.

**Robot vacuum.** Type Vacuum, Entity `vacuum.roborock_s7`, Controls Pause, Dock and Locate, Show When state is not `docked`. Values: Progress `sensor.roborock_s7_cleaning_progress`; Secondary value `sensor.roborock_s7_battery`, label Battery.

**Thermostat.** Type Climate, Entity `climate.hallway`, Controls on, Show Always or When state is not `off`.

**EV charging.** Type Custom, Entity `sensor.ev_charging_power`, Title Car, Show When state is `on` with Condition entity `binary_sensor.ev_charging`. Values: Progress `sensor.ev_battery_level`; Secondary value `sensor.ev_time_to_full`, label Full in.

**Solar production.** Type Custom, Entity `sensor.solar_power`, Layout Status, Show When state is `above_horizon` with Condition entity `sun.sun`. Values: Secondary value `sensor.solar_energy_today`, label Today. States compare as text, so a condition on the power sensor itself would need both `0` and `0.0`.

**Travel time.** Type Custom, Entity `person.alex`, Title Alex, Show When state is not `home`. Values: Primary value `sensor.alex_to_home_travel_time` (a Waze or Google travel time sensor); Secondary value `sensor.alex_to_home_travel_time`, attribute `distance`, label Distance, unit km.

## Card and progress bar settings

| Setting | Default | Notes |
| --- | --- | --- |
| Heading | Home Assistant | **Home Assistant**, **Integration**, **Entity name** or **Custom**. Integration names the integration behind each card's entity, such as `LG ThinQ`: the card says Home Assistant until Home Assistant has named it, and keeps saying so if it cannot (an entity without a registry entry, say). Entity name is the card entity's name in Home Assistant, such as `Washer Current status` |
| Heading text | (empty) | Shown for Custom, on every card. Empty shows only the icon |
| Buttons | Icon and label | Or **Icon only**, for every card's buttons. Each icon-only button keeps its name for screen readers |
| Colors | Theme | **Theme** follows Kiosk Satellite's light and dark themes. **Custom** uses the six colors below in both, starting from the light theme's own |
| Background, Outline | `#EFEDE9`, `#E3E0DA` | Shown for Custom. The card and the `+N more` button, and the hairline around a card |
| Text, Secondary text | `#444444`, `#5D6066` | Shown for Custom. Titles and values; the heading, status, labels, secondary value and notes |
| Accent | `#488284` | Shown for Custom. Activity icons, button text and icons, and the bar while Progress bar is Theme |
| Controls | `#E8E6E1` | Shown for Custom. Buttons, the current/target chip and the bar's track |
| Background opacity | 100% | 20 to 100%, in both color modes. Lower lets the screensaver show through |
| Progress bar | Theme | **Theme** uses the accent. **Solid** uses Bar color. **Gradient** runs from Bar color to Gradient end across the whole bar, so the color at the tip shows how far along it is |
| Bar color, Gradient end | `#488284`, `#749C6F` | Kiosk Satellite's teal and sage green |

The Live, Reconnecting and Unavailable colors, and the color of error notes, always follow the theme (Live alone takes the night color at night): they carry meaning, so a custom palette cannot make an unavailable card look live.

**Alarms.** On KS 2026.11.30 or later, the cards hide during the kiosk alarm’s sunrise and ringing phases, over the dashboard too. Snooze or Stop lets them return over the dashboard, or when the screensaver is still active, unless KS reports hidden widgets, a blank screen or Now Playing. If the first alarm read fails, the plugin reports that it is waiting and retries until KS supplies a phase. **Show preview** overrides this. On earlier KS versions, keep cards clear of the alarm controls.

**At night** the cards follow the Clock screensaver. While it shows its Night colors, every card takes them in place of Theme or Custom colors: the night text color for titles, values, icons, buttons, the Live label and the progress bar, softened for secondary text, outlines and the controls, on the Flip style's card color or the night background. Background opacity and Buttons stay as set. The day colors come back when night ends. If the Clock's **Hide widgets and At a Glance** clears its face at night, or the screen is blanked (Night mode's black screen-off, or the screen-off timer), the cards hide too and, unless **Show over the dashboard** is on, stop following their entities until the widgets or the screen come back; **Show preview** still shows them. Status dots, the Reconnecting and Unavailable labels and error notes keep their meaning colors.

**Over the dashboard.** With **Show over the dashboard** on, the cards also show while the screensaver is off, for a kiosk that rarely runs one. Only cards whose Show condition is met appear, so set **Show** to a state such as running for each activity; with none showing, nothing is drawn and nothing takes taps. The cards sit over the dashboard but under Kiosk Satellite's own pages and views, Quick Controls (the menu on releases before 2026.12.27) and Now Playing, and move over the screensaver when it starts. Their entities stay followed while the setting is on, also while the cards hide at night, for Now Playing or for an alarm, so leaving the screensaver never drops and reloads them. Night colors stay on the screensaver; over the dashboard the cards keep their day colors. An expanded `+N more` list closes by itself once cards leave and the rest fit. **Show preview** still shows every card, on top.

**During Now Playing** the cards hide while the player is on screen over the screensaver, whether it fills the screen or shares it with the screensaver, and paused or not, so they never cover its controls. Unless **Show over the dashboard** is on, they stop following their entities until the player leaves; music playing with no player on screen does not hide them. **Show preview** still shows them.

## Layout settings

| Setting | Default | Notes |
| --- | --- | --- |
| Show over the dashboard | Off | Also show the cards while the screensaver is off, see **Over the dashboard** above |
| Maximum cards | 3 | 1 to 6 |
| Position | Top left | Screensaver Agenda's nine places or **Custom**. Top positions grow down, bottom ones grow up, middle ones stay centered on the stack. Left, center and right line the stack up |
| X, Y | 24, 24 dp | Shown for Custom: the stack's top-left corner from the top left of the kiosk area, with no inset. Kiosk Satellite keeps the stack on screen |
| Size | 100% | 60 to 200%. Presets keep 24 dp from the edges at 100%, scaled with Size. Buttons keep a 44 dp touch target |

Positions match [Screensaver Agenda](https://github.com/jtscott/ks-screensaver-agenda), so the two can share a screen. Both follow **Settings > Device > Scale UI**. Changing X or Y while a preset is chosen redraws nothing.

**Show preview** and **Hide preview** are buttons at the end of the Layout settings, and plugin actions for gestures and the drawer. The preview shows every enabled activity, also one whose Show condition is not met, with a note saying so, for placing the cards. **Its buttons are live: Pause, Dock, Warmer or an action pressed in the preview controls the real device.** The preview is not a setting, so it never syncs to other kiosks and ends with the session.

## Fleet behavior

The plugin's settings travel with Kiosk Satellite's own plugin and settings sync. Each kiosk then reads Home Assistant on its own and draws its own cards. There is no kiosk-to-kiosk traffic, leader or shared state. An activity's identity is its type and entity (numbered if repeated), so every kiosk derives the same one from the same settings without writing anything back. Home Assistant supplies each activity’s visibility condition. Each kiosk also follows its own screensaver and alarm state.

## Data and privacy

The plugin reads the alarm phase and, for a Timers activity, the kiosk's timers locally from KS. It declares `host.control` only for the timer buttons, which send `controlTimer` when someone presses one. It uses the existing KS connection and account for Home Assistant. It subscribes to the entities its activities read while the cards can show. It calls `get_config` once per showing for a thermostat without its own step, and a service only when someone presses a card's button. With the Integration heading it reads the card entities' registry entries (`config/entity_registry/get_entries`) and each of their integrations' manifests (`manifest/get`) once, one call at a time, for their names. It makes no network connections of its own, stores nothing outside Kiosk Satellite's plugin settings and logs no entity data.

## Known limitations

- Attributes are typed by name. There is no attribute picker yet.
- States show as Home Assistant reports them, with underscores as spaces and a capital first letter (`run` shows as `Run`), not translated.
- Climate shows `°` without the unit and does not adjust heat/cool ranges, humidity, fan or preset modes.
- Progress ranges are whole numbers from 0 to 10000.
- Custom X and Y place the stack's top-left corner, but Kiosk Satellite moves a stack that would run off screen.
- A finish time in the past shows as a time of day or a date, not as an elapsed time.
- The expanded list starts closed again whenever Kiosk Satellite rebuilds the view, such as after a theme or Scale UI change.
- A tap on a card outside its buttons does nothing; it does not wake the kiosk.
- KS does not report when the Clock or Weather Mood face shows **Skip** before an alarm. Position the stack clear of that button if you use it. The Black screensaver’s **Hide all extras** setting is also unavailable to plugins on KS 2026.11.36.
- Text is English.

## Credits

- [Kiosk Satellite](https://github.com/jxlarrea/kiosk-satellite) by Javier Larrea, whose [plugin SDK and tools](https://github.com/jxlarrea/kiosk-satellite-plugins) (Apache-2.0) are in `sdk/` and `tools/`, taken from that repository on 2026-10-26 and last refreshed on 2027-01-01. `tools/community_plugins.py` adds one change: it checks each DEX file's declared size and reads at most its declared size, so a small compressed JAR cannot expand in memory before it is refused, and it refuses a forged size or broken data as an invalid JAR.

## Development

Needs JDK 17+, Python 3 and an Android SDK with platform 35 and build-tools.

Maintenance follows a two-week cycle; see [MAINTENANCE.md](MAINTENANCE.md) for its scope and rules.

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
export ANDROID_HOME=$HOME/Library/Android/sdk
python3 tools/test.py
python3 tools/build.py --android-platform 35
```

For testing a local build, install `dist/live-activities-<version>.zip` with **Plugin Manager > Developer Tools > Install from ZIP**, on the kiosk or in the remote admin. Then enable it.

### Checks on a device for 0.5.1

- On KS 2026.12.11 or later, add a Timers activity with Controls on and start a voice timer. Over the screensaver and, with **Show over the dashboard** on, over the dashboard: the countdown must move each second without a flicker or a skipped second, and the bar fill with it. A five-minute timer at Size 100 and 120 must never show an ellipsis, and the title must not re-wrap. Hold a finger on a button while it counts: the press must still work.
- Pause, Resume and Cancel it, and Dismiss one that rings. Share a timer from another kiosk and check its card names that kiosk and its buttons change it there.
- Let the screensaver go and come back, and turn the screen off and on: the countdown must be right when it shows again.
- On a release before 2026.12.11, the plugin's status must say Timers need 2026.12.11 while other activities still show.

### Checks on a device for 0.3.2

- With preview off on KS 2026.11.30 or later, enable the plugin while a test alarm is already ringing. The alarm controls should remain visible and tappable. Snooze, let it ring again and stop it. Check that the cards return only when the screensaver is still active and otherwise allows them. Repeat with sunrise enabled and with the Clock’s night widgets hidden.
- During a test alarm, start and end **Show preview**. Only the explicit preview should put cards over the alarm.
- Compare an outside tap with **Only allowed users dismiss it** off and on (KS 2026.11.32+). With the lock on and no allowed user present, an outside tap must leave the screensaver up. Try **+N more** separately and record whether the stack expands without dismissing the screensaver.

### Checks on a device for 0.3.0

- Over a running screensaver, tap a card, one of its buttons, `+N more` and **Show fewer**. Each must act and leave the screensaver up; a tap off the cards follows the kiosk’s dismissal settings.
- With a Clock screensaver running, start music so Now Playing takes over, full screen and, with **Show alongside screensaver** on, shared. The cards must hide in both. Pause the music: they stay hidden while the paused player stays on screen, and come back over the Clock when KS puts the player away. Closing the player with its own button ends the screensaver instead, and the cards must not appear on the way out.
- At night with the Clock's widgets showing, dismiss the screensaver: the cards must go without turning to day colors first.
- Turn on **Launch Now Playing when music starts playing**, let the screensaver open for the music, then stop playback. KS closes the player and ends the session: the cards must not appear on the way back to the dashboard.
- At night with **Hide widgets and At a Glance** on, open and close Now Playing over the Clock: the cards must stay hidden. **Show preview** must show them over the player.

Releases are built by GitHub Actions: publishing a GitHub release tagged `vX.Y.Z` runs `.github/workflows/build.yml`, which tests, builds and attaches the manifest, ZIP and checksum. The tag sets the version.

`tools/test.py` runs `LiveActivitiesTest` once in UTC and once in America/Denver, then checks the manifest against Kiosk Satellite's rules (`tests/check_manifest.py`) and runs the SDK's own tool tests. `tools/check-sdk.py /path/to/kiosk-satellite` checks that `sdk/` matches the app.

The icon is drawn in `docs/icon.svg`; after changing it, render `assets/icon.png` with `sips -s format png docs/icon.svg --out assets/icon.png` on macOS.

Source: `Settings` parses the settings, `Cards` turns them and Home Assistant's states into card models (no Android, so the tests cover it), `ActivityOverlay` draws them, and `LiveActivitiesPlugin` runs the lifecycle.
