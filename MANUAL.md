# ICdetection — User Manual

ICdetection is an open-source Android application for passive cellular-network auditing and anomaly
analysis. It observes the information Android exposes, compares each observation with the device's
own history and, when configured, cross-checks cells against a public tower database.

This manual explains how to install and operate the application, read its results, investigate
incidents and export evidence. It describes the current version; what changed in each release is in
[CHANGELOG.md](CHANGELOG.md).

> **Important:** ICdetection is an anomaly detector, not a device that can prove the presence of an
> IMSI catcher. A warning means that the observations deserve examination. It does not identify an
> attacker or establish intent by itself.

## Contents

1. [What ICdetection does](#1-what-icdetection-does)
2. [Installation and setup](#2-installation-and-setup)
3. [Monitoring behaviour](#3-monitoring-behaviour)
4. [Reading cellular data](#4-reading-cellular-data)
5. [Heuristic diagnostics](#5-heuristic-diagnostics)
6. [Baseline maturity](#6-baseline-maturity)
7. [Temporal phases](#7-temporal-phases-13-23-and-33)
8. [Main heuristic families](#8-main-heuristic-families)
9. [History and retention](#9-history-and-retention)
10. [Forensic capture](#10-forensic-capture)
11. [Exporting a forensic case](#11-exporting-a-forensic-case)
12. [Exporting antenna history](#12-exporting-antenna-history)
13. [Responding to a credible alert](#13-responding-to-a-credible-alert)
14. [Privacy and evidence handling](#14-privacy-and-evidence-handling)
15. [Technical limitations](#15-technical-limitations)
16. [Troubleshooting](#16-troubleshooting)
17. [Responsible use](#17-responsible-use)

---

## 1. What ICdetection does

ICdetection works passively and locally. It does not transmit radio commands, attack cellular
networks or require root access.

While monitoring, it can:

- Observe the serving cell and the cellular information exposed by Android.
- Record MCC, MNC, Cell ID, TAC, PCI, channel, RSRP, RSRQ, SINR, radio technology and Timing Advance
  when available.
- Evaluate seventeen heuristics (H1–H17) in every analysis cycle; thirteen count as evidence (H8 is a
  data-quality flag, H9 is reserved, H12 was retired in 3.1.0 and H17 runs in shadow mode).
- Learn the historical behaviour of repeatedly observed cells.
- Require suspicious behaviour to persist through three analysis phases, or two when two
  high-value historical or physical checks fail together (they can share data; see *Shared evidence*).
- Explain which checks passed, failed or could not run.
- Preserve incidents separately from routine antenna history.
- Capture and export a forensic package around qualifying incidents.

The available observations vary by phone, modem, Android version, operator, radio conditions and
power-saving restrictions.

Physical interpretation — channel data quality (H8), geographic distance (H11) and band downgrade (H14) —
follows the radio technology of the actual `CellInfo` observation. The 4G/5G label shown by Android
is presentation context; an NSA icon cannot make its LTE anchor behave like a physical NR cell.

---

## 2. Installation and setup

### Installing

ICdetection requires **Android 12 or later**: it collects cells, service state and the 5G display
state through callbacks that exist from Android 12 on.

Releases are published on [F-Droid](https://f-droid.org/packages/com.alexisgordr.icdetector/) and
as an APK on the project's GitHub Releases page, and can also be built from source with
`./gradlew assembleDebug`. F-Droid checks that its build is identical to the signed GitHub APK, so
both are the same app with the same signature and can update each other; a new version can take a
few days to reach F-Droid. Every version is the same app
(`com.alexisgordr.icdetector`, *ICdetection*), so a newer release installs over an older one and
keeps its data; a build signed with your own key cannot update the published APK, so uninstall
first.

**Moving from v2.10.x to 3.0 requires a clean install.** Export anything you want to keep (history
CSV, forensic cases), **uninstall v2.10.x** and then install 3.0. History and settings start
empty. Installing 3.0 over v2.10.x would still upgrade the old database safely
(old rows keep the new fields empty), but mixing data from both sides of the 3.0 methodology changes
is not supported.

**3.1.0 needs a full reinstall as well.** It is a design update together with a security update
that fixes bugs, and several of the fixes change how rules are evaluated, so data from 3.0 and 3.1.0
cannot be mixed. Export what you want to keep, uninstall the app, install the current version and choose **Start
from scratch** on the first start (restoring a 3.0 backup would bring the old data back). Set the
location mode again afterwards.

**3.2.1 installs over 3.2.0 or any 3.1.x.** Nothing to export or reinstall. Coming from 3.2.0 the
database is not touched (schema 27 in both). Coming from 3.1.x the history is kept and moved to
schema 27 on the first start. That step cannot be undone: an earlier version cannot open the
database afterwards, so going back to 3.1.8 means reinstalling. Make a backup first
(*Settings → Backup*) if you may want to.

**One thing that step changes in old rows.** Coming from 3.1.x, the migration clears the stored
coordinates of rows that look like the trace of a bogus GPS fix: one or two located rows more than
about 5.5 km from the rows before and after, written on a cell known at the place left. Those fixes
caused false alarms in the field. It is a judgement, not a proof: a real trip that stayed on one
large (rural) cell and left only one or two located rows loses those coordinates too, and they
cannot be recovered. The rows themselves are kept. A backup made before updating keeps the
original positions.

**Going back a version.** Android does not install an older version over a newer one. To return
from 3.2.1 to 3.2.0: make a backup in the app, uninstall, install 3.2.0 and restore the backup,
which 3.2.0 accepts because the schema is the same.

> The field-collection campaign restarted on 3.1.0 from a full reinstall, and a new stage of its
> data starts on 3.2.0 without one; see [IMPORTANT.md](IMPORTANT.md).

**First start.** A new install first asks *"Do you want to restore a backup?"* with two
options, **Restore a backup** and **Start from scratch**. Nothing is recorded until you choose: the
app does not start monitoring, and the monitoring service refuses to start by any other route.
- *Restore a backup* checks the file (see [Backup and restore](#backup-and-restore)), restarts
  the app and restores it. If you cancel the file picker, or the restore fails, you are back at the
  question and nothing has been decided.
- *Start from scratch* begins with empty data. The answer is stored only after checking that
  every database, file and setting was really deleted; if not, you stay on the question and can
  try again.
- If the phone already has ICdetection data that did not come from this install (for example,
  copied by a transfer tool), the question says so: starting from scratch deletes that data,
  restoring replaces it, and a failed restore keeps it intact.
The answer is stored only after the restore has finished and been verified, or after the deletion
has finished; an interruption brings the question back. An install where the app was already used
on this phone (it has its own settings, which never travel in backups or transfers) is not asked.

### Permissions

Grant the permissions the app requests. Location permission is essential because Android protects
cellular identifiers as location-sensitive data; GPS also enables geographic consistency checks
against where each cell was seen before.

If a permission is unavailable, ICdetection continues with the remaining information, and the
affected rules report `N/A`.

The **phone** permission lets the app read the network and the visible cells. From 3.2.0 it is also
used to know whether a voice call is in progress, only to label the 2G/3G alert (see *2G/3G network
alerts* below). The app never reads a phone number, the call log or who is calling, and stores
nothing about calls.

The phone's own **Location** switch must be on as well: with it off, Android delivers no cells to
any app. The app then says *Location is off* and records nothing until it is back on.

From 3.1.0 the app also declares **RECEIVE_BOOT_COMPLETED**, a normal permission with no dialog. It
is only used by **Settings → Resume monitoring after a reboot**, which is off by default. With it on,
and only if monitoring was on when the phone shut down (the **Stop** button of the notification turns
that off), a notification appears after the restart: **The phone restarted — tap to resume
monitoring**. Tapping it opens the app and monitoring resumes from there. Nothing is started in the
background: the app does not request background location, so a monitoring service started at boot
would receive neither location nor cells.

### Text size

**Settings → Text size** makes all the app text larger: *Normal* (default) or *Large* (×1.25).
(3.1.3 also had *Extra large*; it did not fit on many screens and was removed in 3.1.4, which
moves it to *Large*.) It applies straight away, to every screen and dialog, on top of Android's own
font size (**Settings → Display → Font size**), which the app already follows. It is a display
setting only and travels in backups. With large text, rows that share the width between several
values change their layout so nothing is cut: the cell identity on the main screen becomes a 2 × 2
grid, route cards in Geometry and Topology show their counts on a line of their own, and the
**GEOM** panel shows the Timing Advance and its distance one under the other.

### Background monitoring and battery

For longer sessions:

1. Allow ICdetection to run in the background.
2. Exclude it from Android and manufacturer battery optimisation:
   **Settings → Apps → ICdetection → Battery → Battery optimization → Don't optimize**.
3. Confirm that its persistent monitoring notification remains visible.

**If monitoring could not start.** Android can refuse to start the monitoring service (for example
on Android 12 or later when the app is not allowed to start a foreground service at that moment, or
on Android 14 or later without location permission). From 3.1.0 this is never silent: a regular
notification says **Monitoring stopped — open the app to resume**, the main screen shows the same
message with the reason (the exception class) and a **Resume** button, and the next start writes it
in the terminal. Nothing is recorded while monitoring is stopped.

While the monitoring service runs, ICdetection keeps a GPS-only location stream and the collection
loop active, including with the screen off, so H11, H13 and H16 have contemporaneous positions. This
intentionally uses more battery; the persistent notification says that continuous GPS is active. The
app does not request the privileged battery-optimization exemption itself.

- **Location turned off:** Android gives no cell information to any app while the phone's location
  is off. Monitoring keeps running and the main screen shows *Searching for signal*. Cells come back once location is on again. On
  some phones the system sends no list at all instead of an empty one; up to 3.1.5 that could close
  the app in the background (#49). From 3.1.6 it is handled like an empty list, and the terminal
  says once *The system delivers no cells (null list); is location turned off?* From 3.1.7 the app
  does not restart the telephony callbacks while the system location is off (or the precise
  location permission is missing), and says so once in the terminal (*No cells: the system location
  is off…*). Before, it restarted them every ~30 s, and on some phones that reached Android's limit
  of listeners per app and crashed it in the background (#49).
- **Low battery:** below 5% while unplugged, continuous GPS and the collection wake lock pause, and
  resume automatically when charging starts or the battery recovers.
- **Missing coordinates:** if a scheduled sample is recorded without coordinates, ICdetection
  requests a bounded high-accuracy fix. A fix is applied only to the newest coordinate-less record
  of the same complete cell identity, and only if that record is from the last 2 minutes. Otherwise
  the coordinates stay empty; the app never invents, reuses or retroactively assigns a stale position.
- **GPS indicator:** the main screen shows **● GPS OK** when the analysis has a usable position
  (GPS on, fix younger than 2 minutes, accurate and consistent) and **● NO GPS** (*SIN GPS*)
  otherwise. It is checked every 5 seconds while the screen is visible and never turns the GPS on.
  In Smart and Adaptive it stays OK between attempts while the last fix is still usable. With
  monitoring stopped it shows NO GPS.
- **Location mode:** **Settings → Location mode**. Names and descriptions follow the app language:
  *Continuo / Continuous*, *Inteligente / Smart*, *Adaptativo / Adaptive*.
  - **Continuous** (default): the existing GPS stream remains active with the screen on or off.
    Use it for field campaigns where location continuity matters. Failed normal precise-fix
    requests retain their existing backoff; forced requests retain their existing behavior.
  - **Smart**: attempts a GPS fix roughly 45 seconds after the previous successful fix or the
    end of an unsuccessful attempt. A probe stops on success or after 20 seconds; the first
    saving-mode probe after service startup gets 45 seconds for acquisition. Requests caused by
    suspected anomalies or screen events share a minimum 30-second interval and cannot overlap.
    **Handovers:** a change to a cell not seen in the last 10 minutes always wakes the GPS: it opens
    or extends one continuous window until 60 seconds after that change, also with the screen off,
    so the GPS stays active during a journey; a recent fix never skips that window. With poor
    reception, a new cell gets a short 20-second attempt instead, without waiting for the 2-minute
    limit, and only if the last attempt of any kind started at least a minute earlier: at most 20
    seconds of searching per minute, so a run of new cells (a train in a tunnel) cannot keep the
    GPS searching. Every attempt that actually starts counts towards one shared limit. A change back to a cell seen in the last 10 minutes (the phone hopping between
    two cells while you are still) does not open or extend the window; it reuses a fix younger than
    45 seconds and otherwise asks for one. This keeps the battery saving at rest. Cells are compared
    by full identity and all times use the monotonic clock.
  - **Adaptive**: retains continuous GPS with the screen on while reception is usable. With the
    screen off, it requests fixes on relevant events, at most once a minute.

  **H16 coverage:** H16 needs a fix under 10 s old at *both* ends of a handover. In Smart and in
  Adaptive with the screen off, the GPS window opens when the handover is detected, too late for the
  observation before it, so H16 will be `N/A` (no recent fix for the previous cell) most of the time.
  It fails closed and matches the battery policy; only Continuous gives H16 regular coverage. Keep it
  in mind when reading the not-evaluated column (`NotEvaluatedHeuristics`).

  **Poor reception:** Smart and Adaptive pause repeated acquisition after three failed probes
  (or Smart windows without any new live fix). Either saving mode also stops a continuous stream
  after three minutes without a new usable GPS fix; further handovers cannot extend that search.
  Periodic retries wait 2, then 5, then at most 10 minutes after failure. A cell change, screen
  event or suspected anomaly can request an earlier probe, at most once every 2 minutes during
  poor reception; events do not reset the failure count. One newly delivered usable fix restores
  the normal policy. GPS reception loss suggests an obstruction, not necessarily a building:
  tunnels, garages and other conditions can behave similarly. Repeated cached positions cannot
  clear the poor-reception state. No Wi-Fi/cellular position provider is added.

  Cellular scanning continues while GPS acquisition pauses. Fresh coordinates for every cell
  cannot be guaranteed, especially in fast travel or indoors. Fix age is checked using elapsed
  realtime, so changing the clock does not make an old position fresh. The existing 2-minute age
  limit remains. Location-dependent rules can be `N/A`; battery savings require measurement on
  the device. Switching to a saving mode changes the availability of detector inputs.

  Each history row records the selected mode it was observed with (`CONTINUOUS`, `INTELLIGENT` or
  `ADAPTIVE` in the CSV), and the
  monitoring notification title shows the active mode.
- **After a phone restart,** collection resumes when you open the app again. The gap is reported as
  an interrupted-collection notice, never silently hidden.

### Notifications and sound

ICdetection uses four notification channels, which you can configure separately in
**Settings → Apps → ICdetection → Notifications**:

| Channel | What it shows | Sound |
|---|---|---|
| **Monitoring** | The persistent notification (cell, signal, verification), updated every few seconds. Also, only with *Notify signals under test* on, the notice *Signal under test (not an alarm)* | Always silent, whatever the channel setting |
| **Security alerts** | A confirmed network anomaly, once per episode | Keep it alerting so you hear an alarm |
| **2G/3G network** | Use of or change to 2G/3G, once per episode (see below) | Silent unless you choose *Notification and sound*; then as this channel and Android allow |
| **Stable-Site silent notices** | An unusual cell change at a known place, once per episode (see *Stable-Site*) | Never: low importance, no sound, no vibration |

A confirmed alarm sounds only through its *Security alerts* notification, once per episode; there is
no extra tone repeating while the alarm lasts. If notifications are off, or *Security alerts* is
silenced or has its sound set to *None*, the main screen shows **ALARMS ARE MUTED** with a button that
opens that channel's settings. The *2G/3G network* and *Stable-Site silent notices* channels are
independent: silencing one does not silence another, and the warning only looks at *Security alerts*.

One other cue is a short tone at notification volume (it respects silent, vibrate and Do Not
Disturb): the very-strong-signal warning (at most once a minute).

### 2G/3G network alerts

**Settings → 2G/3G network alerts** chooses what happens when the phone starts using a 2G or 3G
network: **Off**, **Notification only** (default, silent) or **Notification and sound** (only if you
choose it). Using 2G/3G is not a confirmed attack: it also happens with weak 4G/5G coverage or during
calls without VoLTE, and it does not change the score, rules or alarms.

**Voice calls (from 3.2.0).** Without VoLTE, every call moves the phone from 4G/5G to 3G or 2G for
its duration (*circuit-switched fallback*), so the alert used to fire on every call. It is not
hidden, because a forced downgrade during a call is also a moment an attacker could use; it changes
form:

- An episode that **starts during a call** (ringing or in progress) gives a quiet notification,
  *2G/3G during a call*, with no sound even in *Notification and sound* mode. On an incoming call
  the network falls back a few seconds before the phone rings: the first notice is then replaced
  by the quiet one.
- If the phone is **still on 2G/3G one minute after the call ends**, you get the full alert,
  *still on 2G/3G after the call*, as for any episode.
- The app reads only whether a call is active, never a number, with the phone permission it
  already has. If Android does not tell it, everything behaves as before 3.2.0.

On a phone with *Allow 2G* turned off, or without a 2G radio, a 2G alert can never appear because
the downgrade itself cannot happen.

The alert is given **once per episode**. An episode starts with the first 2G/3G reading (marked as a
*change from 4G/5G* when the previous reading was 4G/5G) and stays open while the phone keeps using
2G/3G, including short returns to 4G/5G and moments without service. It closes after **1 minute in
a row** on 4G/5G with service: a 2G/3G reading or a loss of service (no active cell, Airplane mode)
restarts that minute without closing the episode. After it closes, the next 2G/3G reading starts a
new episode. Each episode leaves one line in
the terminal, also with alerts off. The terminal line and the notification also show the **last earlier signal observed** before
the episode, as context only; it is not scored, and it may not be the reading immediately before (its
age is not kept). A missing or invalid value reads *earlier signal unknown*. The notification has an
**Airplane mode settings** button; the
app never switches Airplane mode on by itself. Some devices also offer an **Allow 2G** setting (often under
*Network & internet → SIMs*); turning it off avoids 2G but not 3G. Its presence and location depend
on the manufacturer, Android version and operator, so the app does not link to it. The setting travels in backups; restoring a backup made before
it existed sets *Notification only*.

### External verification (removed in 3.1.0)

Up to 3.0, the app could look up the serving cell in OpenCellID with your own API token, optionally
through a SOCKS5 proxy. **3.1.0 removes it**, together with the token and proxy settings: the app no
longer queries any public database. The lookup never changed the score, so no rule depends on it.
A token stored by an earlier version is deleted the first time 3.1.0 runs.

The `Verified`, `ApiLat` and `ApiLon` columns stay in the database and the history CSV so the file
format does not change: from 3.1.0, `Verified` is always `PENDING` and `ApiLat` / `ApiLon` are empty
(see *Exporting antenna history*). Rows recorded by earlier versions keep the values they had.

### Latency detection (removed in 3.1.0)

Up to 3.0, an optional probe sent HTTPS `HEAD` requests to three third-party endpoints to correlate
network latency with radio quality (H12). 3.1.0 removes it, with its setting, its `NET` indicator on
the main screen and its notification. H12 keeps its number and is always `N/A` (see *Retired rules*).

### Mobility Familiarity and Geometry (experimental)

Mobility Familiarity remembers serving-cell transitions seen in independent journeys. It describes
route history as `UNKNOWN_ON_ROUTE`, `OBSERVED_ON_ROUTE` or `KNOWN_ON_ROUTE`; it never calls a cell
trusted, verified or legitimate and cannot change any security decision.

A trip opens only after confirmed `MOVING`. Its cells and directed edges are persisted, including
across service or process restarts, and the current trip is evaluated only against aggregate counts
from earlier committed trips. Pending edges are committed once, after the trip has movement and at
least three distinct serving identities. A trip closes after three minutes of sustained static state,
ten minutes on the same serving cell without conclusive motion, or six hours at most. These
durations are measured with the phone's monotonic clock (it keeps counting in deep sleep and ignores
date or time changes); the civil clock only dates what is stored. If the civil clock moves more than
two minutes away from the monotonic one during a trip (manual change, time zone, network time), the
trip closes as `CLOCK_CHANGED` at its last observed civil time, so its stored times are never
inverted or stretched, and a new trip can start. After a service or process restart, an open trip
resumes only if continuity can be shown: same device boot, its monotonic reference, at most fifteen
minutes since it was last seen and no civil clock jump. Otherwise (reboot, restored backup, upgrade
from an earlier build, longer gap) it closes as `ABANDONED` at its last observed time, without
adding duration, and is committed only if already valid. Within a trip, the same
continuity rule as Topology applies: after a loss of service, a gap or a restart without
continuity, the next cell is a new reference of the same trip and no edge links it to the previous
one; after a restart in the same boot, the first edge needs at most two minutes since the last
observation. Closed trip detail is kept for 90 days; pruning it does not reduce the aggregate
`trip_count`. The experimental familiarity rule requires two incident edges that each appeared in at
least three earlier trips.

**Two different things.** *Familiarity · earlier trips* describes the **cell**: the rule above,
applied to every stored edge that enters or leaves it, counting only trips already committed. The
service (the `[MOBILITY]` terminal line, `cellHistory=`) and Geometry (*Current cell · earlier
trips* and each node) use the same rule on the same data, so they show the same value. The
**arrival** in the current trip is separate: the terminal line gives `arrival=priorTrips=n`, how
many earlier trips used the connection just taken, or `arrival=none` when the trip has not changed
cell. A cell can be known from earlier trips and still be reached by a new connection.

Geometry shows accumulated transitions and confirmed historical trips separately. During an open
valid trip, an optional `n → n+1` preview never changes the confirmed count until the service closes
and commits the trip. Opening or closing Geometry has no effect on a trip. **EXPORT GEOMETRY**
creates one ZIP with CSV, GraphML and metadata files: complete cellular identities and route
relationships, but no GPS coordinates. Review it before sharing.

### Stable-Site protection (shadow mode)

Stable-Site learns coarse local sites while the phone is physically static. A site is an approximately
500 m grid bucket stored as a derived hash; the site tables keep no exact coordinates. Four
overlapping grids reduce false site changes caused by GNSS jitter near a boundary.

**Motion.** Motion evidence advances only when Android delivers a genuinely new GPS fix. Two minutes
of precise, coherent fixes are required for `STATIC_CONFIRMED`; missing or inaccurate GPS yields
`UNKNOWN`. A poor fix temporarily reports `UNKNOWN` but preserves the good window for up to
60 seconds; longer gaps reset it. Order, freshness and durations use the phone's monotonic clock
(time since boot, which keeps counting in deep sleep), so changing the date or time does not affect
them; a late or cached fix older than 60 s, or one from before a reboot, is ignored. The calendar
date is used only to group rows by day.

**Neighbour capability.** A complete neighbour identity follows the full path. When Android withholds
the Cell ID but supplies RAT, ARFCN and PCI, the app records a local `RF_CONTEXT` fingerprint scoped
to the hashed site; it is not a Cell ID and is not globally unique. It accepts only RAT-specific
Android ranges and excludes unavailable sentinels; signal strength is never part of it. With no
usable neighbours the site remains `SHADOW_READY` and the export explains why. Timing Advance does
not take part in this decision.

**Maturity.** A site becomes active only after seven serving days, three static days, three
neighbour-baseline days and thirty serving observations. New sites, movement, unreliable GPS and
unavailable neighbours cannot activate a hold. A single serving sighting does not make an identity
known: corroboration needs three serving days or two neighbour days.

**What it learns from.** Only clean, published cycles count towards these days and observations: no
evidence rule failed (sub-threshold included; H8, a data-quality flag, does not count), the cell is
not suspicious, Local Cell Trust found no contradiction, and no temporal confirmation streak or
multi-signal episode is open after the cycle. A cycle discarded before publication teaches nothing. Otherwise a
transmitter that kept triggering alarms at home for three days would become a known cell of the site
and, as a neighbour, corroborate itself in two. The site's own unverified-cell marker does not block
learning: it is the novelty Stable-Site measures, and a new legitimate cell must still be able to
become known.

**Shadow mode.** At an active site, a serving identity new to that site may meet the
`SITE_UNVERIFIED` conditions. Stable-Site only reports this — the terminal says that it *would* apply
the hold — while trust learning, forensics and alarms remain unchanged. Novelty is stored as one
episode, so GPS loss, unknown motion and service restarts do not turn one serving period into
repeated triggers. This lets the false-positive rate, including legitimate sibling sectors, be
measured before any enforcement.

**Silent notices.** **Settings → Stable-Site silent notices** is on by default (*Available once the
place reference is ready. They do not trigger alarms.*). Only an episode that **started** at a place
whose reference was already prepared (`ACTIVE`, the maturity above, unchanged) can notify: in the
cycle that sees the serving cell change, the app evaluates the place and keeps that episode as
*pending a notice* only if the place was mature then. An episode that started while the place was
still learning, without a reliable location, or before this version never notifies, even if the
place matures while it is still open. A pending episode posts one notice — *Unusual change at this
place* — in a cycle whose result is published when **all** of these hold:

- the phone is confirmed still (`STATIC_CONFIRMED`). That already needs recent, accurate fixes: the
  motion classifier ignores fixes older than 60 s (monotonic clock) and inaccurate ones, and a site
  key needs a location with accuracy ≤ 50 m;
- the place is still mature and there is something to compare: the place and the previous serving
  cell are known;
- the existing shadow criteria are met (the serving cell is new at this place and the previous one
  was habitual: the same conditions that mark *Novelty recorded in shadow*).

Otherwise it abstains and the episode is stored as before. An analysis discarded because the cell
changed or collection was interrupted never notifies; the episode stays pending for the next valid
cycle. An episode that started while moving at a mature place notifies once when later evaluated
still. The notice uses its own channel (low importance, no sound, no vibration; never *Security
alerts* and never a tone), says the change can come from network maintenance or the operator and
that **it does not confirm an attack**, and opens that episode when tapped. If the episode is no
longer stored (closed episodes are deleted 120 days after they were last seen; all are deleted when
Stable-Site learning or the history is reset), the app says so. Score, rules, anomaly confidence,
Local Cell Trust, temporal confirmation and alarms are unchanged, and Stable-Site stays in shadow
mode.

At most one notice per episode: the pending mark is cleared, and written to disk, before the notice
is attempted, so readings, reopening the app or a restart never repeat it. Reaching maturity
never notifies by itself and never replays earlier episodes. Episodes in a restored backup never
notify: a restore clears the pending mark. If you turn the setting off, a pending episode is used up
without a notice, the episodes are kept, and maturity never turns it back on; turning it on later
does not replay them. The terminal says whether the notice was posted, not shown because Android
notifications or the channel are off, not posted because notifying failed, or skipped by the
setting; in every case the episode is kept and the analysis continues. The place view shows
*Reference still learning*, *Reference ready: silent notices available* or *Notices turned off by
the user*.

**Export.** Use **History → Topology → Export Stable-Site** after collection. The ZIP contains
`sites.csv`, `site_cells.csv`, `motion.csv` and `shadow_episodes.csv`: hashed site keys, serving and
neighbour days and observations, motion bands and episode timing, but no exact site coordinates. The
cell and episode files contain complete cellular identities; treat the ZIP as sensitive movement and
context data. The app asks for confirmation before exporting, and the ZIP includes `PRIVACY.txt`.

**`motion.csv`.** One row per site, day and motion state (`STATIC_CONFIRMED` or `MOVING`), overwritten
by each saved evaluation of that day. `duration_s` is the length of the motion classifier's window at
the **last** saved evaluation (at most about 3 minutes): it shows how long the latest run of fixes
lasted, not how long the phone was static that day. `accuracy_band_m` and `displacement_band_m` are
rounded down to 10 m and belong to the same evaluation. The terminal also tells a window that is long
enough but whose positions are too spread out (`POSITIONS_DISPERSED`) from one that has not lasted two
minutes yet (`INSUFFICIENT_DURATION`).

**Site keys are not anonymous.** A site key is a deterministic, **unsalted** SHA-256 hash (first
10 bytes) of a cell of a fixed ~500 m grid. The same place gives the same key on every phone and in
every export, and anyone can compute the keys of every grid cell in an area (a candidate search) and
match them, so a key can be linked to an approximate location of about 500 m. Cell identities,
first/last-seen times, days, observation counts and motion bands can also reveal habits such as where
you spend nights or work hours. The hash avoids storing exact coordinates; it does not provide
anonymity. A transmitter present throughout the first days can influence the first baseline;
local history cannot establish external truth.

**Viewing it in the app.** **History → Topology → VIEW STABLE-SITE** shows what Stable-Site has
learned, read only, in two levels:

- **Plain view.** Each place shows *Learning this place* (`BOOTSTRAP`/`LEARNING`), *Reference being
  prepared* (`SHADOW_READY`), *Reference prepared* (`ACTIVE`) or *Not enough data* (`UNAVAILABLE`),
  with the requirement still missing and the line *Analysis only: it does not change alarms*. A
  prepared reference is not a protection: Stable-Site stays in shadow mode. The detail lists the
  requirements (days connected, days still, days with nearby cells, observations of the connected
  cell) as met or pending against the same constants as the maturity policy; it is not a countdown.
- **View technical details** (collapsible): stored key (no names, no coordinates), internal state
  and reason codes, neighbour capability, progress bars, dates, full-identity cells and RF
  fingerprints (local context, not cell identities). Nothing is removed; only the layout changes.

Cell changes in a place are its episodes. *Observed change* means the cell changed;
*Novelty recorded in shadow* means it was marked as a novelty at some point of the episode (no
alarm). That mark is kept for the whole episode and is shown apart from the **last saved
evaluation**, whose date, place state at that moment, reason and movement are translated as stored;
missing values read *Not enough information*. None of this names a cause or is an alarm.

**Routes.** Tapping a route in Topology opens its own detail view (back with the arrow or the
phone's back) with **Stable-Site episodes of this route**, paged per site with *Load more*:
episodes with the same stored previous and new cell (A→B) that start no later than the last time the
route was seen (a 2-minute query margin, not proof of association). They relate to the route as a
whole: a route is an aggregate without the time of each handover, so an episode cannot be attributed
to one specific transition. Different sites are listed apart; episodes without a stored site appear as
*No associated site*; with no match the detail says *No associated Stable-Site context*.

**Changes in 3.2.0.** A cell that is another sector of a base station already established at the
site (same operator, tracking area and eNodeB) does not count as new there, provided the cell
itself has clean history on three earlier days; the reason stored is
`SIBLING_SECTOR_KNOWN_AT_SITE`. The only trigger in the first weeks of field data was such a
sector. An episode that starts without a fix of 50 m or better can still give its silent notice if,
within 5 minutes and with the episode open, a precise fix inside the error circle of the starting
fix confirms the mature site. The phone counts as moving only when two fixes in a row say so (by
speed or by distance), and one outlier fix no longer prevents it from counting as static.
Stable-Site remains in shadow: it never changes the score, the confidence or the alarms.

### Local profile (shadow mode, experimental)

The local profile learns how the serving signal of each cell usually looks **on this phone** and
records, for every saved history row, how far the observation is from it. It complements H1–H16
without changing them. It is not an IMSI-catcher detector and does not resist evasion: a transmitter
present while the profile learns, or one that imitates the usual signal, looks normal to it.

**What it learns.** Per cell (MCC, MNC, TAC, Cell ID and radio technology): the mean and spread of the
serving level (`DBM`) and, on LTE/NR, the quality (`RSRQ`). Everything else is fixed in the code and
identical on every phone. The detector's own score, alerts and rule results are never used for
learning.

**How learning is protected.**

- Missing, impossible, older than 30 days or future-dated readings are ignored, as are repeats.
- At most 48 samples a day, so one long session weighs no more than a day. Profile days are **UTC
  days** (in Spain they change at 01:00 or 02:00 local time), for this cap and for the three
  distinct days that maturity needs.
- A reading more than 4 spreads away from a formed reference is quarantined (counted, not learned).
- The mean and the spread can shift by at most one noise floor (3 dB for `DBM`, 1.5 dB for `RSRQ`)
  per day.

A burst of unusual readings therefore cannot redefine normal in a day. A slow change sustained over
many days is slowed, not prevented.

**Sustained quarantine after a real change.** The reference belongs to a **cell identity** (MCC, MNC,
TAC, Cell ID and technology), not to a place. If the signal of that cell changes for good for a
legitimate reason — the operator re-tilts or re-powers the antenna, you move your desk to another
room, a new building blocks the path — readings can fall more than 4 spreads away from a formed
reference (one with at least 20 samples). Those readings are quarantined, every time: the profile
keeps reporting high deviations for that cell, and the reference does not follow the change, because
quarantined readings are counted but never learned. They also do **not** count as learned evidence:
the time of the last learned evidence does not move. If no reading is accepted any more, the
reference becomes *stale* 30 days after that **last learned evidence**, and the next reading starts
a new generation that learns the new level from scratch (30 samples on 3 days again). The 30 days
are therefore not counted from the start of the change: any reading that is still accepted (within 4
spreads) is learned, moves the last evidence forward and postpones staleness, while also pulling the
mean by at most one noise floor per day. The app does not reset a reference by itself because of
many quarantined readings, and the thresholds are fixed. If you know the change is legitimate and do
not want to wait, use **RESET LOCAL PROFILE** (below). None of this reaches the score or alerts.

**Maturity.** A reference is used only after 30 samples on 3 different days. After 30 days without
new evidence it becomes *stale* and starts learning again. **Maturity is not validation**: it means
the phone has seen enough of that cell, not that the method has been shown to detect anything.

**Shadow mode (always on).** Each new **observation** is first evaluated against the existing
reference and then learned. One reading can be saved in several history rows (for example the
periodic row and a confirmed alarm of the same cycle); all of them carry the same observation
identity, and the profile evaluates, learns and counts that observation **once**, linked to the
first row saved. The other rows stay in the history and are shown with that evaluation. The check
uses what is stored, so it also holds after a restart or a restore. About 1 observation in 10 is kept for evaluation only, so held-out results stay honest.
On first use, the profile also learns from the last 30 days of history (never from a restored
backup), holding out the most recent 20 % of those observations: the split is a cut at an instant,
so the held-out part covers however much time those observations span, not a fixed number of days. Nothing reaches the score, confirmation, alerts, trust or
forensic cases; if the profile fails, the row is saved unchanged and, with the option on, Settings
shows the error.

**Levels.** Deviation = `|value − mean| / spread`; the largest one sets the level: below 2 `NONE`,
below 3 `LOW`, below 4 `MODERATE`, otherwise `HIGH`. These cut-offs are conventions, **not
calibrated**: a deviation is not a probability and `HIGH` is not an alert. When it cannot judge
(incomplete identity, no or immature or stale reference, another phone model, technology or
algorithm version, no usable metric) it reports `ABSTAIN` with the reason.

**Experimental option.** *Settings → Local profile (experimental)* is off by default and can be
turned off at any time. When on, it only shows the latest evaluation, its time and cell, and how many
references are usable now, marked *not an engine decision*. It cannot add, silence or lower an alert,
or skip `1/3 → 3/3` confirmation. Every evaluation stores its mode, and every change of the option is
logged with time and app version.

**Viewing evaluations.** With the option on, *Settings → Local profile → VIEW EVALUATIONS* (or the
**Local profile** tab in History) lists the stored evaluations, newest first, 50 at a time: normal
observations, signal deviations and abstentions, filterable by level. The detail shows only what was
stored at the time — the reference used comes from the saved evidence, and when it was not stored the
view says so; the current profile is never used for past evaluations. It also shows the linked
history observation and what the saved row tells about H13 (failed, not evaluated, no failure
recorded, or unknown before 3.0); H13 and the profile look at the same signal, so agreement is not
independent confirmation. Nothing in this view raises alerts or changes any result.

**Reset.** **RESET LOCAL PROFILE** deletes only what was learned; history, alerts and past evaluations
are kept, and learning starts again. Use it after restoring a backup from another phone model, or
after a major change of surroundings.

**Another phone model.** References are tied to the phone model that learned them. With a reference
from another model, the evaluation always abstains (*another phone model*) and learning does not mix
the two while that reference is still current. Once it has expired — more than 30 days between its
last learned evidence and a new reading — that reading starts a new generation learned on this
phone, as with any stale reference. A reset does the same at once.

**Backups.** The option is not saved in backups, and restoring one always turns it off (logged as
`OFF`). References learned on a different phone model are not used for evaluation; they are
relearned on this phone once they expire (30 days after their last learned evidence), or at once
after a reset. On the same model they keep working but are as old as the backup.

**Comparing results.** Schemas 22, 23, 24 and 25 only add tables, columns and indexes, so existing
data is kept (schema 25 adds the last evaluated result and failure count of each handover route). Schema 24 adds the observation identity to new history rows and evaluations; rows and
evaluations stored before it have none and are **not** rewritten; evaluation counts from earlier
builds may include a reading evaluated twice.
Older rows have empty profile columns. Each reference carries a *generation* (new after a reset,
staleness or algorithm change), so evaluations of different references are never confused. Compare
evaluations only within the same `ProfileAlgorithm`; references from algorithm 1 are relearned
automatically.

**Changing the algorithm version (known limitation).** An evaluation is unique per history row (and,
since schema 24, per observation), whatever its algorithm version. If a future version raises
`ProfileAlgorithm`, its first-use learning runs again, but its held-out evaluations of observations
that already have one from the previous version cannot be stored: they are skipped as an expected
conflict and the earlier evaluation is kept, never replaced. A real storage failure is different: the
first-use learning is rolled back and not marked as done, so it is retried. Before raising the
version, decide whether the new version needs its own evaluations of the same observations (that
needs a schema change with migration and tests) or whether its held-out set may cover only
observations not yet evaluated, and document it. This version does not change it.

**Before widening its role.** Extra alerts would need evidence the app cannot produce on its own:
held-out deviations across several phones, models and places; a false-positive rate per level in
normal use; the same analysis with a known disturbance; and a calibration. Until then the algorithm
is marked as not validated and the option stays display-only.

### Signals under test (shadow mode)

From 3.2.1. Two checks that compare the serving cell with its own history on this phone. They run
in shadow: they do not change the score, the temporal phases, the alarms or the rows stored in the
history, and they are not counted among the rules H1 to H17.

**Same cell, another tracking area.** The app identifies a cell by MCC, MNC, TAC, Cell ID and
technology. A transmitter that copies a real cell and changes only the TAC, because a tracking area
change is what makes a phone identify itself, therefore arrives as a cell never seen, with no
history for any rule to compare. This check looks across the TAC: the same MCC, MNC, Cell ID and
technology, known under one TAC, now under another.

**Known cell, another bandwidth.** The bandwidth of an LTE cell is fixed by the operator and
announced by the cell, and the phone decodes the carrier over exactly that width. The check reports
a cell on a channel at a bandwidth it has never used there. No width is wrong in itself: the cell
is compared only with itself. LTE only (Android does not report the bandwidth of an NR cell), and
only for a reading whose radio fields are settled (section 3).

**What both need.** History of the real cell: a value becomes a reference after 10 observations on
2 different days, counted over settled rows only. The same bar makes a new value stop being
reported, which is what happens when an operator really moves a cell to another tracking area or
refarms a band. Without a reference they say nothing, so they are silent at a place visited for
the first time and for an identity that is new altogether.

**What you see.** One line in the terminal, once per visit to the cell:

```text
[IDENTIDAD sombra] misma celda con otro TAC: ahora 40001, habitual 40000 (en sombra, no puntúa)
```

In English: *same cell under another TAC: now 40001, usual 40000 (shadow, not scored)*.

**Settings → Notify signals under test** is off by default. With it on, the same event also gives:

- a silent notification, *Signal under test (not an alarm)*, on the monitoring channel; and
- an observation forensic case (section 10) with the 60 seconds before and the 60 seconds after,
  at most one per cell and hour.

The setting is for every signal under test; today there are these two. The usual alarms do not
depend on it. It is saved in a backup, and a backup without it leaves it off.

**Limits.** A transmitter that keeps the real TAC and bandwidth is outside both checks. One that
stays for two days is accepted after having been reported during them. They have been replayed
over about seventy days of one phone's history, where they reported nothing, and have not been
tested against real equipment. What they cover of a documented adversary, and what they do not, is
in [docs/devilray-coverage.md](docs/devilray-coverage.md).

---

## 3. Monitoring behaviour

Start the monitoring service from the main screen. While active, the app repeatedly reads what
Android exposes and re-evaluates the cellular environment.

**Cadence.** With ICdetection on screen, fresh radio telemetry is requested once per second so the
graphs move responsively. With another app in front it uses a three-second cadence, and with the
screen off a ten-second low-power cadence. Handovers are delivered by Android as events and do not
wait for those intervals. The modem may coalesce measurements, so repeated points can legitimately
have the same value.

**Telephony watchdog.** If more than 30 s pass without a cell list, whether from Android's events
or as an answer to the app's own requests, the app restarts its telephony callbacks at the fourth
request made during that silence. The terminal records each restart: *"Watchdog: telephony callbacks restarted; N s
without cell deliveries."* An occasional restart is harmless; frequent ones point to a modem or a
power-saving setting that is withholding cell data.

**Dynamic states.** A rule may move from `N/A` to `PASS` once GPS, neighbour data or local history
becomes available, and later to `FAIL` if a new measurement becomes inconsistent.

**Continuity.** Confirmation counts consecutive observations of the same cell. It starts again — and
the terminal says why — after:

- a **signal loss** (empty cell list, abstention, airplane mode, or the phone's location turned
  off): *"Continuity interrupted by signal loss"*;
- a **gap of more than 2 minutes without readings**, even when no loss was reported (for example in
  deep sleep): *"Continuity interrupted by a gap without readings"*.

After either, the `1/3`, `2/3` phases, H1's isolation streak and H14's previous band start from
scratch. A normal handover or the refresh button does not interrupt anything.

**Why there are no cells (from 3.2.0).** When Android delivers no cells the app says which of
these it is, on the main screen and in the notification: *Airplane mode*, *Location is off*,
*no precise location* (permission or setting) or *no signal*. With the phone's location off
Android gives an app no cell at all, so **nothing is recorded** until it is turned on again; the
notice has a button to the location settings, and the terminal notes how long the gap lasted.
Until 3.1.8 all of them read *no signal / airplane mode*.

**Stopping (from 3.2.0).** The **Stop** button, in the app and in the notification, stops
collection at once and it stays stopped, also if you open the app again, until you press
**Resume**. After an app update a notification offers to resume, because Android stops the service
when it replaces the app.

**The first reading after a cell change (from 3.2.0).** Some modems deliver the first reading of a
new cell with the new Cell ID but the PCI, channel and power of the cell just left; the next
reading, a few seconds later, is correct. Judged as it came, that reading looked like a cell
alternating identities (H15), a power far above its history (H13) or a changed identity (local
confidence). Now H13, H14 and H15 show `N/A` for a reading whose PCI or channel differ from the
previous reading's until a second reading repeats them (`handover_sin_asentar` after a cell change,
`rf_sin_asentar` on the same cell), unless that channel and PCI are already known for the cell. If
no two readings agree within three readings or 30 s, the rules run again on what there is. The
row is still written, marked so that it is not used as radio history (`rf_settled`, database
schema 27), and a second row follows when the reading settles. On upgrading, rows of earlier
versions that show the same pattern are marked the same way; nothing is deleted.

**Results always belong to their reading.** The time, GPS position and service state of each history
row are those of the moment the reading arrived, not of the moment the analysis finished. If the
signal is lost or the serving cell changes while an analysis is still running, its result is
discarded instead of being shown, alerting, being stored or teaching Stable-Site. Only records of the
serving change itself are kept: the handover route, the mobility trip and the Stable-Site episode.

**Interruptions.** If the service stops or the device restarts while an incident or forensic capture
is open, the record is closed as `INTERRUPTED`. The app never describes an unobserved period as
continuous monitoring.

### Local cell confidence

The main status card shows a confidence percentage and one of five states: `NEW`, `LEARNING`,
`ESTABLISHED`, `CHANGED` or `QUARANTINED` (any failed evidence rule; H8 and H9 do not count). A sixth
state, `SITE_UNVERIFIED`, exists in the code for Stable-Site enforcement, which is off; it cannot
appear while Stable-Site runs in shadow mode. The percentage grows from clean observations across days,
GPS evidence, stable RF identity and trusted handover routes. Reaching `ESTABLISHED` takes at least
fourteen distinct days within a 90-day window; rapid sampling is capped and cannot accelerate trust.
Detailed radio and coordinate analysis uses the latest 500 clean rows, within which at least eight
located and ten RF observations are needed, so a long indoor period without GPS can delay
eligibility.

The maximum is 98%. `ESTABLISHED` is not proof that a transmitter is genuine; it means the current
observation matches a repeatedly observed local pattern. A changed parameter is shown immediately and
excluded from further learning, but an alarm requires an RF contradiction (PCI or channel) plus a failed
geographic (H11) or handover (H16) check, and still passes through temporal confirmation. These are
two different signals, not necessarily independent ones: H11 also reads the cell's PCI/channel
history, H11 and H16 use the same GPS fix, and a legitimate re-planning or a wrong fix can cause both. Failed observations are
quarantined from learning.

PCI values are learned inside their ARFCN carrier, so legitimate carrier aggregation does not look
like an identity change. A permanent operator reconfiguration is kept apart from the trusted profile
for at least fourteen coherent days, and accepted only with enough located observations, trusted
transitions and no recent alternation with the previous PCI on the same carrier. A carrier added
beside the old one (carrier aggregation, or a new carrier from the operator) follows the same path:
until it matures it is reported as changed and kept out of learning, and then it is accepted even
though the old carrier stays in use, because the veto only looks at the same carrier.

---

## 4. Reading cellular data

| Field | Meaning |
|---|---|
| MCC | Mobile Country Code |
| MNC | Mobile Network Code |
| Cell ID / CID | Identifier reported for the observed cell |
| TAC | Tracking Area Code |
| PCI | Physical Cell Identity at the radio layer |
| ARFCN / EARFCN / NR-ARFCN | Radio channel number, depending on technology |
| Radio | Technology derived from Android's cellular-information type |
| RSRP | Reference-signal received power |
| RSRQ | Reference-signal received quality |
| SINR | Signal-to-interference-plus-noise ratio, when available |
| TA | Timing Advance, when the modem provides a usable value |

Blank or unavailable data is preferable to an invented measurement. Some modems fill LTE neighbours
with placeholder values (TAC `65535`, Cell ID `268435455`); ICdetection shows those as `N/A`.

### Radio context

The **RADIO CONTEXT** card on the main screen and the **RADIO** tab (History → RADIO) show the
serving cell's connection state (`PRIMARY`, `SECONDARY`, `NONE`, `UNKNOWN`), bandwidth, declared
bands, additional PLMNs and closed subscriber group (CSG, a possible femtocell); the secondary
carriers; the service state (in service, emergency only, out of service, radio off) with data/voice
registration, roaming, network PLMN and SIM PLMN; every visible cell; and recent service-state
changes, exportable to CSV.

Radio context is collection only: it never changes the score or triggers an alert. The serving cell
is the one the modem declares as `PRIMARY_SERVING`; if a declared primary has unusable telemetry, the
cycle abstains instead of promoting a secondary. The terminal logs `[RADIO]` when the serving cell or
its carriers change and `[SERVICIO]` when the service state changes. "Not reported" means the modem
or Android did not provide the field.

### Verification states

The `Verified` column keeps the five values of the external verification used up to 3.0
(`VERIFIED`, `NOT_FOUND`, `REJECTED`, `ERROR`, `PENDING`). That verification was removed in 3.1.0:
every new row is `PENDING`, and only rows recorded by earlier versions can hold another value. None
of them ever changed the score.

### Threat score

The score is a decision aid, not a measured probability that an IMSI catcher exists. The engine
combines available evidence, limits double-counting between related signals and considers the
cell's historical reputation. Missing evidence stays unavailable instead of becoming suspicious.

**One penalty per kind of evidence (from 3.2.0).** Every cycle starts at 100. Rules that describe
the same physical fact form a group, and only the largest penalty of each group is subtracted:

| Group | Rules | Most it can subtract |
|---|---|---|
| RF dominance | H1, H2, H6, H7, H13, H14 | 25 |
| Mobility | H10, H11, H15, H16 | 30 |
| Weak identity | H4, H5 | 20 |
| Independent | H3 | 30 |

Until 3.1.8 every failed rule was subtracted on its own, so a strong cell whose neighbours look
dead lost 45 points (H2 and H7) for one fact and raised an alarm; a festival antenna does that.
Now it scores 75, is shown in amber with both reasons, and does not alarm. No rule and no group can
take the score below 70 alone: **an alarm by score needs two different kinds of evidence**. H11,
which could subtract up to 65 on its own, is capped at 30. When two rules of one group fail, the
rule list says so under the evaluation count. The anomaly confidence already used these groups and
does not change. Scores from 3.2.0 are not comparable with earlier ones where two rules of a group
failed together.

---

## 5. Heuristic diagnostics

The diagnostics view shows the state and explanation of each rule:

- **PASS:** the rule ran with sufficient data and did not detect its suspicious condition.
- **FAIL:** the rule ran and detected its condition. One failed rule does not confirm a threat.
- **N/A:** the rule could not make a defensible decision with the available data.

Common reasons for `N/A`: the modem does not expose the measurement; GPS is unavailable or
inaccurate; the baseline is not mature; too few observations exist; the serving cell is a CSG
femtocell (H1, H2, H5, H6 and H7); the rule is reserved (H9), retired (H12) or in shadow mode (H17). `N/A` is an honest abstention, not a defect — the
explanation names the missing prerequisite.

**H1 (isolated cell)** with no neighbours and strong signal shows *"pending confirmation (x/3
deliveries)"* until three fresh deliveries confirm the isolation; only then can it fail.

From 3.1.8 H1 is evaluated only once the app knows that the modem reports neighbours at all. Some
modems never do (on the phone of #51 every delivery came with no neighbours), and there *no
neighbours* describes the firmware, not the network. The app keeps a window of the last 200
deliveries per technology: if more than 5 % brought neighbours, the modem reports them and H1 is
evaluated as before; if none did across three or more different sites (eNodeB on LTE), H1 is `N/A`
(`H1(sin_vecinas_modem)`); in between, and on a fresh install, H1 is `N/A` too
(`H1(vecinas_sin_verificar)`). The verdict can change both ways and survives restarts; the terminal
writes one line when it changes. The cost: in a truly rural area with no neighbours on three base
stations in a row, H1 abstains as well.

### H16: mobility sanity

The **MOBILITY SANITY · H16** card audits a real serving-cell transition. It combines the distance
the phone actually travelled, GPS accuracy, cells visible as neighbours just before the handover, the
locally learned observation zones of both cells and trusted previous transitions. A neighbour
announcement or a trusted route does not override a mature, contradictory geographic baseline.
Without enough samples at both ends, H16 abstains; it never treats a cell as suspicious merely for
being new.

The travelled distance is only measured from **two GPS fixes of their own**: each end of the
handover needs a fix taken less than 10 s before its observation (the same freshness as live fixes),
with a valid timestamp, and the two must be different fixes. A position reused from before (an
accepted position can be up to 120 s old) would read as "0 m" without showing that the phone was
still, so H16 says `N/A` with the concrete reason (no fix, fix older than 10 s, invalid or future
timestamp, the same fix at both ends). This check comes before the geometry and before the
visible-neighbour and learned-route shortcuts, and an `N/A` transition never counts towards learned
routes. Two different recent fixes at the same coordinates are a real measurement of rest and are
evaluated.

The learned zones are where this phone was attached to each cell, not the cells' coverage: two rural
macrocells learned only at home and at work cover the road between them together, and a handover
halfway has little movement and distant zones exactly like an attack. So H16 also uses where the
phone is. The jump is incoherent only when the phone is in (or next to) the previous cell's learned
zone and the new cell's zone is far from it: still at home, and a cell learned kilometres away
appears. Outside the previous cell's zone (between both zones, or already in the new one) H16 says
`N/A` with that reason; such a row is not marked as failed, so its position keeps feeding the learned
zones.

- `COHERENT` — the available movement evidence explains the handover.
- `INCOHERENT` — mature local evidence describes a physically implausible jump while the phone is in
  the previous cell's zone. H16 has low weight and cannot confirm an alert on its own.
- `N/A` — no handover yet, insufficient or stale GPS, a local zone still learning, or a distant jump
  with the phone outside the previous cell's zone.

There is deliberately no universal one-kilometre rule: rural macrocells, urban small cells, terrain,
load balancing and operator policy make fixed tower-spacing thresholds unreliable.

Each learned zone is built from up to 40 clean located samples of the last 30 days, spread across
distinct days (each day gets a turn, and inside a day the samples are spaced along it), not the 40
most recent, so one long recent stay elsewhere does not move the zone's centre on its own.
The geometry view uses exactly the same samples.

### Offline geometry view

The **GEOMETRY** tab draws observation centres, P90 coverage of the phone's own samples and known
handover routes entirely on-device. It makes no map or external request and does not alter the
score. LTE sectors grouped under one eNodeB are highlighted when unusually far apart — a review
signal only, since distributed radio deployments can produce the same pattern.

### Topology explorer

**History → TOPOLOGY** shows the directional handover graph learned by the device: unique cells,
routes, total handovers and **learned** routes. A handover is *learned* when it passed H16 with two
contemporaneous, precise GPS fixes and was added to the local route reference; this is a mobility
criterion, not proof that either cell is legitimate. Each route keeps its full origin and
destination identities, observation count, learned count, last H16 state, learned ratio and most
recent timestamp. Filters separate all routes, learned routes and routes worth reviewing, and each
filter shows how many routes it has (for example *12 ALL*, *3 LEARNED*, *0 REVIEW*). The screen
is read-only: it cannot change the score, H16 or the transition baseline.

**Last reading versus last evaluated result.** The state shown is the one of the **last observed
handover**: COHERENT, REVIEW (it failed H16) or **NOT EVALUATED** when H16 said `N/A` (with its
reason when it was saved). A route created only by mobility trips, with no handover observed, shows
**NO HANDOVER SEEN**. If the last reading is `N/A`, the last evaluated result (PASSED/FAILED) is
shown apart with its date — it is not the result of the current reading.

**REVIEW filter.** It lists routes with at least one FAILED recorded. `N/A` on its own never puts a
route there. Failures are counted since schema 25. For routes stored before it the app does not
invent the past: if the last stored reading was FAILED, it says there was at least one failure
(how many is unknown); if it was PASSED or `N/A`, it says earlier failures are unknown — never that
the route never failed.

**What counts as an observed handover.** A route A→B is recorded only when the serving cell changes
from A to B with cellular continuity. Continuity is broken by a loss of service (no cell, Airplane
mode, or a declared primary cell without a usable signal), by more than two minutes without
readings, and by a restart of the service or the phone that cannot show continuity. After a break,
the first cell is a **new reference**: H16 says `N/A` (service interrupted, new reference) and
neither Topology nor the mobility trips get a route from the cell before the break. A valid serving
cell without GPS does not break continuity: the change of cell was observed and is counted; only
its geometry cannot be checked (H16 `N/A` for GPS, never learned).

**EXPORT TOPOLOGY** creates a ZIP with `cells.csv`, `transitions.csv`, `topology.graphml`,
`metadata.json` and `SHA256SUMS.txt`. GraphML opens in tools such as Gephi or Cytoscape. The export
contains no API credentials, IMSI, IMEI or phone number, but cell identities and routes can reveal
habitual movements; review it before sharing.

---

## 6. Baseline maturity

Historical rules need repeated observations before they become reliable. The maturity indicators
show whether enough local history exists.

The RSRP power baseline, the RSRQ/SINR fingerprint and PCI identity stability only use a cell once it
is **trusted**: at least 5 clean observations (score ≥ 85, no failed rule) on 2 different days within
the last 30 days. Power and fingerprint also need 5 samples within 500 m of your position.

- **NEEDS 2 DAYS** (*NECESITA 2 DÍAS*): the cell has not yet earned trust.
- **WAITING** (*EN ESPERA*): the cell is trusted, but the row has no data for another reason — no GPS
  fix, away from the stored samples, cell just recovered.

This is expected: observations are stored meanwhile, and once the cell becomes trusted all clean
samples from the window count at once. *Local reputation* has no such gate. Until a new cell is
trusted, only clean observations can train the geographic, signal, RSRQ/SINR and RF-identity
baselines, so a suspicious observation cannot redefine the reference that will judge it.

A new installation naturally shows immature baselines and several `N/A` results. Run the app
regularly in familiar areas, let it observe legitimate cells under normal conditions, avoid deleting
the database without a reason, and allow days or weeks for history-dependent fingerprints to mature.
Mature baselines improve context but do not guarantee correct attribution: operators legitimately
reconfigure their networks.

---

## 7. Temporal phases: `1/3`, `2/3` and `3/3`

A cycle is suspicious when its score is below 70 (`score < 70`). Two rules subtract exactly 30:
MCC mismatch with the SIM (H3) and RF identity instability (H15). Alone, each leaves the score at 70, on the
boundary, so neither starts the phases by itself; they count only together with another failure or
through a multi-signal episode. This is a design decision that has not been validated yet, not a
property shown to be desirable: whether H3 or H15 alone should be enough will be reviewed with field
data. From 3.2.0 the same holds for every rule and every group of rules (section 4, *Threat
score*): none crosses the threshold alone.

**A suspicion that rests only on the position (from 3.2.0).** When the only failed rules are H11
and/or H16, each of the three cycles needs a **new GPS fix**. Reading the same fix again neither
advances nor breaks the count, and the app asks for a fresh fix meanwhile. Before, one bogus fix
read in three cycles completed `3/3` by itself.

ICdetection does not confirm a threat from one suspicious cycle:

1. **`1/3` — observation begins.** An incident opens and forensic capture starts, including the
   pre-event buffer.
2. **`2/3` — suspicion persists.** A second consecutive cycle remains suspicious.
3. **`3/3` — persistent incident.** The behaviour persisted for the confirmation window. The app records
   it and posts a **Repeated warning (3/3): network anomaly** notification once per episode on the
   *Security alerts* channel, which sounds as that channel allows (there is no separate tone).

A single or weak anomaly needs three distinct modem observations. If two or more high-value checks —
geographic consistency (H11), signal baseline (H13), RF identity stability (H15) and transition
coherence (H16) — fail in the same observation, two are enough. These checks are not fully
independent (H11 and H16 share the GPS fix; see *Shared evidence* in section 8). Repeated delivery of
the same modem sample never counts as another phase, and a continuity break (section 3) starts
again from zero. An alarm episode closes after 60 s without alarm, measured on the monotonic
clock so that a change of the phone's time cannot shorten or extend it; a new alarm in the same cell
afterwards is notified again.

**Multi-signal episodes.** Weak failures from at least two different rule families (RF dominance, identity,
mobility, cross-layer), seen in at least two fresh observations of the same cell within 90 s, can mark
the cell suspicious even when each one alone is below the threshold. New failing evidence is needed
to start or renew this; after that the mark is held for up to 30 s even if the current observation
has no failures, and a handover ends it. A held observation without new failing evidence neither
advances nor breaks the temporal phases: the hold only bridges normal gaps. An episode alarm needs
three promoted observations that each bring fresh failing evidence (of any family), so the two
failures that open it are not enough on their own. From 3.1.8 two more conditions apply to start or
renew it: among the failed rules there must be a strong one other than H15 (H1, isolated cell, and
H4, MNC count, are weak: a modem that gives no neighbours or a border full of MVNOs is enough to
fail them), and the observation that starts or renews it needs an anomaly confidence of at least
5 %. No single rule reaches 5 % on its own (the highest, H3, gives 4.3 %), so that observation has
to fail rules of two different scorer groups. The value will be calibrated with campaign data. Different families are not proof of independent evidence: they can share inputs and
causes (see *Shared evidence*).

If the condition returns to normal before `3/3`, the episode stays in incident history but is not
presented as a confirmed threat.

### Incident states

- **OBSERVING:** suspicion started but has not reached confirmation.
- **PERSISTENT** (`CONFIRMED` in the database and the exports): the episode reached `3/3`. The
  symptoms persisted; that does not prove an attack.
- **RECOVERED:** conditions returned to normal and the episode closed normally.
- **INTERRUPTED:** monitoring stopped before a reliable closure was observed.

---

## 8. Main heuristic families

No individual rule proves the presence of a rogue base station.

**Cell isolation and neighbours (H1, H4, H5, H7).** A strong serving cell without coherent neighbours
can be suspicious, but rural coverage, indoor deployments, modem limitations and temporary network
conditions look similar. H4 (MNC) and H5 (TAC) only produce data when the modem fills in the
identity (MCC, MNC, TAC) of the neighbours it reports. That depends on the phone — its modem and
firmware — not on the technology: the same LTE network can come with full neighbour identities on
one phone and with only frequency, PCI and signal on another. Most phones report neighbours the
second way, so on most phones H4 and H5 stay `N/A` almost all the time. That is a limit of what the
phone exposes, not a sign of anything about the network, and the other rules are unaffected. Some
modems report no neighbours at all; from 3.1.8 H1 is `N/A` there (section 5).

**Femtocells (CSG).** When the serving cell declares a closed subscriber group, it is a femtocell:
isolated, strong, a few metres away and on its own TAC by design. The indicator is broadcast by the
cell itself, so a rogue cell could declare it too. The exemption therefore also requires local
history: the same full identity must already have at least 10 stored rows on at least 2 distinct
days in the last 90 days, counted before the current reading. Then H1, H2, H5, H6 and H7 are `N/A`
(stored as `H1(csg)`, `H2(csg)`, `H5(csg)`, `H6(csg)`, `H7(csg)`) and every other rule runs as usual.
A CSG cell without that history is evaluated like any other cell, so a femtocell you have just
installed, or one you meet for the first time, can fail those rules and alarm during its first day.
The cost is accepted: a transmitter declaring CSG on its first appearance gets no exemption.

**Comparable neighbours only (H2, H5, H7).** These rules compare the serving cell with neighbours of
the **same technology** only. TAC (LTE), TAC (NR) and LAC (GSM/UMTS) are different identifier spaces,
and signal is reported as RSRP (LTE/NR), RSSI (GSM) or RSCP (UMTS), which are not comparable: an LTE
RSRP is typically 20–30 dB below a GSM RSSI for the same coverage. Without same-technology
neighbours these rules are `N/A`. H1 still counts neighbours of any technology (that only makes it
more conservative), and H4 compares MNC, which is shared by all technologies. H5 also uses only
neighbours of the **same operator** (same MCC and MNC, or not reported): a TAC belongs to one
network, so a neighbour of another network always has another TAC, and a foreign neighbour does not
make H5 fail.

**MCC consistency (H3).** H3 compares the country code (MCC) of the serving cell with the SIM's, using
the service state recorded with the same observation. The serving MCC is the cell's own, or the
network code from the service state when the cell does not report one; codes are compared as numbers.

| Situation | Result |
|---|---|
| Serving MCC equals the SIM's | Passed; neighbours are not consulted |
| Different MCC, Android declares roaming | `N/A` (`H3(roaming)`): expected abroad |
| Different MCC, no roaming, a neighbour shares the serving MCC | `N/A` (`H3(frontera)`): a foreign network coherent with its surroundings, typical of a border |
| Different MCC, no roaming, no neighbour shares it | **Failed**: a foreign network on its own. The row stores both codes, e.g. `Inconsistencia MCC: servidora 208 ≠ SIM 214, …` |
| No service state, no SIM MCC or no serving MCC | `N/A` (`H3(sin_servicestate)`, `H3(sin_sim)`, `H3(sin_mcc_servidora)`) |
| From 3.2.0: the serving MCC is a test, private or unallocated code (001, 999, 000, 002–199, 800–899) and the SIM's is another | **Failed**, whatever Android says about roaming and whatever the neighbours announce: `Inconsistencia MCC: servidora 001 es un código de pruebas o no asignado (SIM 226)` |

**Test networks.** 001-01 is the test network code, and the default of the open-source base stations
an IMSI catcher is usually built from. No SIM can roam onto it, so the roaming and border exits do
not apply. Before 3.2.0 such a network was `H3(roaming)` whenever Android declared roaming, which is
what it does on a registration with another country code. A SIM that is itself 001-01 (a lab) still
passes. The 9xx block is left alone except 999: 901 is the shared code of international networks.

**Limitation near borders.** Recognising a border needs at least one neighbour that reports its MCC,
and most modems do not report neighbour identities. If your operator has a foreign partner network
configured as non-roaming, H3 can fail near a border while every neighbour is `N/A`. H3 alone leaves
the score at 70 and does not raise an alarm (section 7), but the row and the CSV show the failure.

**Which entries count as neighbours.** A neighbour is an entry the modem reports as not registered
and does **not** declare `SECONDARY_SERVING`. A secondary carrier (the NR leg of 5G NSA, or an LTE
carrier-aggregation secondary published without "registered") serves this connection, so it is
listed as a secondary carrier and shown in the Radio context, but it is not counted or compared as a
neighbour. The app does not assume that secondaries come from the same site as the primary; it only
uses the role the modem declares. NR entries are not excluded for being NR, and entries in `NONE` or
`UNKNOWN` state keep their previous treatment. The same list feeds H1–H5, H7, the H11 distance
threshold, H16, the Bayesian density factor and Stable-Site learning (for rows from earlier builds,
see *What your own data can and cannot show*).

**Sudden signal changes (H2, H13).** An unusually large power increase can indicate a transmitter much
closer or stronger than expected. Movement, handovers, line-of-sight changes and indoor propagation
also cause abrupt shifts. Weaker-than-usual readings are not treated as suspicious.

**Timing Advance proximity (H6).** When Timing Advance has a known unit, H6 checks proximity only:
it fails when TA implies about 100 m or less while the signal is −60 dBm or stronger. It does not
compare TA with a tower position: the app has no tower coordinates (it queries no public database),
and the phone's own position is never used as the tower's. A missing TA is only taken from a duplicate of the same cell (same
technology and physical cell), never from another transmitter. Many modems omit TA or always return
zero; that "always 0" behaviour is detected per technology and never read as a real distance of zero
metres. From 3.1.0 the decision uses the last 200 readings of each technology: they are a real
measurement when more than 5 % are non-zero across at least two cells, and an unfilled field
(`STUB_ZERO`) when they come from three or more cells and none is non-zero; otherwise the previous
decision stands. A single stray non-zero value no longer switches the detection off for good, and
both changes can happen if the data justify them. TA on 5G NR is not converted to distance, so H6 is
`N/A` there. From 3.1.0 H6 is also `N/A` on GSM (stored as `H6(ta_gsm)`): the GSM index comes in
554 m steps, so index 0 means "closer than 554 m", not 0 m, and cannot show the 100 m that the
proximity check needs. Also from 3.1.0, H6 is `N/A` while it is not yet known whether the modem
measures TA at all (`H6(ta_sin_verificar)`): until the last readings show real values on two cells or
zeros on three, a 0 could be a filler and must not fail H6. A modem found to return only zeros gives
`H6(ta_stub)`. Only values in range are
used: LTE index 0–1282, GSM index 0–219 (also when converting older rows). LTE TA comes only from
Android's getter, never from the manufacturer's text, so some phones report little or no TA. NR TA comes from Android's public getter (Android 14+): despite its name it is the raw 3GPP
T_A index (0–3846), not microseconds, and it is kept as raw context without a distance;
a value read from text, only for NR, is marked `UNKNOWN`.

**Channel data quality (H8).** Impossible or malformed channel values fail, using
technology-specific limits. A failure is a **data-quality flag, not evidence of an attack**: a rogue
cell needs a valid channel for the phone to register on it, so an impossible value describes the
modem's report. H8 subtracts no points, does not feed the anomaly confidence or multi-signal
episodes, and is not shown as a suspicion; its status appears in the terminal audit and the
diagnostics, and its reason is stored in the row (`Calidad de dato: EARFCN 4G fuera de la tabla
3GPP`). The panel shows such a channel in grey, not in the alert colour. The row does not count as
clean, so the references learned from clean history rows skip it; it does not put the cell in
quarantine or stop Stable-Site from learning, and the local profile learns from it like from any
stored row. When the modem does not report the frequency at all, H8 is `N/A`: a missing value is not
an impossible one.

**Ciphering (H9, reserved).** Regular Android apps cannot inspect the modem's ciphering state, so H9
is a reserved rule: always `N/A`, with no points and no weight. It keeps its number so that exports
and the rule list stay aligned. ICdetection does not claim null-cipher or IMSI-disclosure detection.

**Ping-Pong (H10).** Three changes of the full serving identity (MCC, MNC, TAC, Cell ID or
technology) within 10 s while the phone is not moving fast. Without a GPS speed it cannot tell
whether you are stationary, so it reports `N/A`. A serving change enters H10's history when the
reading arrives, so the cycle that observes the third change already fails; a change stays in the
history even if that cycle's analysis is discarded. H10 alone subtracts 25 (score 75) and is not a
suspicion. While it fails, the temporal phases count on the set of identities in the ping-pong
instead of the current cell, so a transmitter alternating between its own identities can still be
confirmed when its cycles are suspicious; and changing between those identities does not notify the
same alarm again. Multi-signal episodes (section 7) still correlate per identity, and the incident
history still records one entry per identity.

**Geographic consistency (H11).** The phone's own GPS history can reveal a Cell ID appearing in
physically inconsistent places. Geographic evidence passes a GNSS continuity gate: a displacement
implying high speed stays provisional until a second, genuinely newer fix continues coherently, so a
single bad fix is not evidence. Operator reuse, database errors and parsing limits must also be
considered. When the cell is far from where it was seen before, H11 adds severity for a different
PCI/PSC or channel only if both values are valid for the same technology; an unknown, invalid or
"not available" value is not a difference. Carrier aggregation is not handled specially here: the
modem can attribute a secondary carrier's channel or PCI to the serving cell, which can still look
like a valid difference. That limit is documented for a separate review.

H11 compares the current position with up to 20 earlier clean located rows of the cell (last 30 days,
not the last 5 minutes, not within 50 m), chosen across distinct days rather than the 20 most recent,
so a few days spent mostly elsewhere under the same large cell do not leave only that place in the
comparison. It fails when at least two of those rows, and at least 30 %, are anomalously far. A rule
of this kind cannot tell a large cell seen for the first time at a second legitimate place from a
cell appearing where it should not: there most earlier rows are far, H11 fails, and that row is not
learned. That is by design, not a sampling issue.

**GPS jumps (from 3.2.0).** A fix more than 2 km from the last accepted one is not used on its own
unless that one is at most 2 minutes old: it waits for a second, different fix that agrees with it.
A jump of more than 25 km with no cell change in between needs three fixes over 30 seconds. And H11
does not use a position that rests on a single fix with nothing to compare it with (the first after
installing or after clearing the history): `N/A`, stored as `H11(fix_sin_confirmar)`. A real trip
gets its coordinates one fix later. On upgrading, positions stored by earlier versions that sit far
from the located rows before and after them, on a cell the phone knows at the place it left, lose
their coordinates; the rows stay.

H11 uses the current position only if the GPS fix is 60 s old or less, measured on the monotonic
clock. With an older fix, or one of unknown age, H11 is `N/A` (stored as `H11(fix_viejo)`): in a
moving vehicle an old position can be kilometres from where the cell is seen. From 3.1.0 the fix also
needs a known accuracy of 100 m or better — the same value stored in the row's `GpsAccuracyM`;
otherwise H11 is `N/A`, stored as `H11(fix_impreciso)`.

**Retired rules.** H9 (hardware ciphering) is reserved: Android does not expose the ciphering state to
an app. H12 (latency + RF correlation) was retired in 3.1.0 with the latency probe, because it needed
an Internet connection. Both keep their number and position so the rule list and the CSV do not
change; they are always `N/A`, never subtract points and never count as evidence.

**Cell churn (H17, shadow mode from 3.1.0).** Over the last 15 minutes, how many distinct full serving
identities (MCC, MNC, area, Cell ID and technology) served the phone and how many serving changes
there were, with the phone's motion. From 3.2.0 the motion comes from how far the phone went in
those 15 minutes, using fixes of 100 m or better: `MOVING` above 300 m, `STILL` when it stayed
within that with fixes over at least half the window and one in the last 5 minutes, `UNKNOWN`
otherwise (expected indoors, where most fixes are worse than 100 m). One bad fix does not change
the state. Until 3.1.8 it was the speed of one GPS fix, so a stop at a traffic light counted as
still; `ChurnMotion` values before and after 3.2.0 are not comparable. A handover is the same as for H10, so an unknown field or an unreadable
Cell ID is not a change. The count starts again after a service loss or a gap of more than 2 minutes.
Many cells and changes are normal on the move; while still, they could be a transmitter pulling
the phone back and forth. The values are stored in every row (`ChurnCells15m`, `ChurnChanges15m`,
`ChurnMotion`) and the terminal shows them with the prefix `[H17 sombra]` (`[H17 shadow]` in
English) when they change, but H17 is not evaluated yet: it is always `N/A`, stored as
`H17(sombra)` in `NotEvaluatedHeuristics`, has no points, no likelihood ratio and is not evidence.
Its thresholds will be set from the campaign data (3.2).

**Band downgrade (H14).** Suspicious moves from high-frequency capacity bands to sub-GHz bands when
the previous signal was strong and there was no progressive degradation. Every 3GPP LTE band is
known; outside the table the band declared by the phone (Android 11+) is used. Band changes between
cells of the same LTE base station (eNodeB) are not penalised, and NR → NR downgrades on 5G SA are
evaluated from the exact NR-ARFCN frequency. Coverage optimisation, congestion, indoor movement and
operator policy can produce similar transitions.

**RF identity / PCI (H15).** Repeated alternation between PCI values on the same carrier. A PCI run
counts as one episode however many samples Android reports, and a stable one-way change is handled
as a reconfiguration, not instability. Operator reconfiguration and modem reporting remain possible
explanations. H15 keeps its own evidence after it fires: besides clean rows, it reads every row that
carries its own reason, also when other rules failed in the same row (a clone that also dominates in
power), since it only reads PCI, channel and time. From 3.1.8 two modem artifacts no longer count
as alternation (#51): a PCI that is a secondary carrier of the same reading on the same channel
(carrier aggregation on one frequency: a clone cannot aggregate carriers with the operator's
network), stored as `H15(agregacion)`; and a PCI that the modem also gives, on the same channel
within 48 h, to another sector of the same eNodeB, stored as `H15(emparejamiento_modem)`. H15
abstains only when that is what removes the alternation; two other PCIs still alternating fail as
before.

**Mobility sanity (H16).** See section 5.

### Shared evidence: when two results are not independent

Some modules read the same inputs or learn from the same history rows. When they agree, that is one
fact seen twice, not two confirmations. 3.0 only documents the overlaps; it changes no weight,
score or rule.

| Modules | What they share | Effect today |
|---|---|---|
| H13 and the local profile | The serving level (and RSRQ) of the same cell. H13 learns from clean history rows; the profile from every stored row (score, rules and H8 play no part). | None on the engine: the profile is shadow or display only. In *History → Local profile* the H13 line says agreement is not a confirmation. |
| H13 power and H13 RSRQ/SINR fingerprint | One cell's signal history. | Already guarded: they share one flag, and the fingerprint only counts when the power check did not fail. |
| H11 and H16 | The current GPS fix and the positions stored for the cell(s) in history. A wrong fix, or a learned zone that is off, can fail both. | **Possible double counting.** Both are in the list of strong failures that shortens temporal confirmation from three phases to two, while the episode tracker already puts both in the same *mobility* family. |
| H11, H15 and local cell confidence | PCI/ARFCN values of the same cell: H11 adds severity when PCI/ARFCN differ far away, H15 looks for PCI alternation, local confidence lists PCI/ARFCN as contradictions. | **Possible double counting** of one PCI change across three outputs. Local confidence also requires a failed H11 or H16 to raise its case, but that is a different signal, not an independent one. |
| H13 and H15 | Same history pool of the cell (they learn only once the cell is established). | Different measurements (power versus PCI); a shared blind spot if the pool was learned in a contaminated period. |
| Stable-Site and local cell confidence | Stable-Site site state. | None while Stable-Site stays in shadow mode (the `SITE_UNVERIFIED` path is disabled). |

The two "possible double counting" rows are left for a later, data-backed decision.

---

## 9. History and retention

The app keeps three kinds of information:

- **Antenna history:** long-term observations used to understand cells and build baselines.
- **Incident history:** security-relevant episodes and their progression.
- **Forensic cases:** detailed evidence captured around qualifying incidents.

Closed incidents and completed or interrupted forensic cases can be deleted individually: expand the
item, choose delete and type exactly the word the dialog asks for — `DELETE` in English, `BORRAR` in
Spanish. Active incidents and captures cannot be deleted. Deleting a forensic case also removes all
its samples, so export it first if it may be useful.

**Delete history** (same confirmation word) removes antenna history, incidents, forensic cases,
transitions, service-state events, Stable-Site learning, route-familiarity trips and the local
profile in one all-or-nothing operation. It is safe while monitoring is running: the service closes the open
forensic case, discards pending writes and in-flight verifications, and restarts its baselines and
episode tracking from a clean state.

Retention and the forensic-sample cap run when monitoring starts and then about once every 24 hours.
Retention uses the phone's clock, so it first checks that the clock is plausible. It is skipped,
and the terminal says why, when its cutoff is later than the newest stored observation. When it
would delete more than 25 % of the history (from 200 rows on), from 3.2.0 it deletes only the
oldest 5 % in that run and says so, and continues in the following runs. A normal daily run deletes
about 1 %. After a pause of more than about 30 days the prune therefore catches up over some days
(up to about a month after a very long pause), and a phone that starts with its date set forward
loses at most that oldest 5 %. Until 3.1.8 the prune was skipped in that case and, with a long
history, never ran again.
The History screen loads the 2,000 most recent rows to keep memory bounded; **EXPORT CSV** still
streams the complete retained database. Export important information before clearing app data or
uninstalling.

The **RF intelligence summary** is computed by the database over the whole history, without
loading rows into memory. Its figures:

| Label | Meaning |
|---|---|
| CELLS | distinct full cell identities (MCC-MNC-area-Cell ID-technology) |
| OBSERVATIONS | history rows |
| AVG SCORE | mean score of all observations |
| SCORE < 70 | cells with at least one observation below the suspicious-score threshold — a low score in one cycle, **not** a confirmed alarm |
| OBS. WITH GPS | observations (not cells) with a position |
| WITH REASON | cells with a stored reason other than clean or sub-threshold, including alarms still being confirmed |
| PERIOD / MOST SEEN / NETWORKS | oldest and newest observation date, most observed cell, top three network types |

---

## 10. Forensic capture

When an episode reaches `1/3`, ICdetection opens a forensic case that preserves context, not only the
final alert. A case can contain:

- up to about 60 seconds before the first suspicious cycle;
- the progression through `1/3`, `2/3` and `3/3`, when reached;
- about 60 seconds after recovery (30 minutes at most in total);
- serving and observed neighbour cells, with RSRP, RSRQ, SINR, PCI, channel, TAC, TA and technology;
- device position and GPS accuracy when available;
- the `verified` field (always `PENDING` from 3.1.0) and, in samples from earlier versions, the
  latency state (empty from 3.1.0);
- threat score, temporal phase and rule diagnostics for each cycle;
- device capabilities and unavailable-data explanations;
- relevant terminal output;
- app version, Android version and device model.

It never stores API credentials, IMSI, IMEI or the phone number.

### Silent trust-contradiction cases

If a complete cell identity previously `ESTABLISHED` moves to `CHANGED` with concrete trust
contradictions, ICdetection opens a neutral observation case. Its identifier starts with `ICD-OBS-`
and the history labels it **Contradiction in established cell · observation case**. This is evidence
preservation, not an alarm. Staying in `CHANGED` does not create repeated cases; returning to
`ESTABLISHED` and changing again is a new transition. If temporal detection begins while the case is
active, the case is promoted and continued without a duplicate.

**Signals under test (from 3.2.1).** With *Settings → Notify signals under test* on, a signal under
test opens the same kind of case: `ICD-OBS-`, silent, with the 60 seconds before and after, and no
effect on the score. At most one per cell of the signal and hour. The sample that saw the signal
stores why in its own field: what was seen, the usual value, how much history backed it, and the
cell and time of the reading that produced it, because the case is opened by the next cycle the app
publishes and that one can already be on another cell. The event of that sample keeps saying what
the detector did (`ANOMALY_STARTED`, `RECOVERY_STARTED`…); it is named
`IDENTITY_SIGNAL_UNDER_TEST` only when the detector had nothing to say. Such a case does not stop a
trust contradiction of the same cell from opening its own case that day.

### Forensic states

- **CAPTURING:** the suspicious episode is still being recorded.
- **POST_CAPTURE:** the condition recovered and the post-event window is being collected.
- **READY:** capture completed normally and can be exported.
- **INTERRUPTED:** monitoring ended before normal completion; partial evidence is kept.

Do not describe an interrupted package as a complete continuous recording.

---

## 11. Exporting a forensic case

Select a completed case and use **EXPORT FORENSIC CASE**:

```text
ICD-YYYY-MM-DD-NNNN.zip
├── case.json
├── timeline.csv
├── cells.csv
├── heuristics.csv
├── trust_site.csv
├── capabilities.json
├── identity_signals.json   (only when a signal under test is in the case)
├── terminal.log
├── terminal_en.log
└── SHA256SUMS.txt
```

| File | Purpose |
|---|---|
| `case.json` | Case metadata, state, timing, summary and device/app context |
| `timeline.csv` | Chronological measurements and analysis state, including the data-quality notice (H8) and every rule's state with its abstention reason |
| `cells.csv` | Serving, secondary-carrier and neighbour-cell observations (`role`), with bands, CSG indicator and secondary carriers |
| `heuristics.csv` | Rule state and explanation by cycle |
| `trust_site.csv` | Local cell confidence (state, percentage, contradictions) and the Stable-Site decision by cycle |
| `capabilities.json` | Data the device could and could not provide |
| `identity_signals.json` | From 3.2.1, and only when a sample carries a signal under test: for each such sample, its time and event, what was seen and what was usual, the observations and days behind the usual value, the cell and time of the reading, how long after it the sample was stored (`storedDelayMs`), and whether it opened the case (`caseOpenedBy`) |
| `terminal.log` | Terminal lines around the case, in order; repeated lines are separate events |
| `terminal_en.log` | From 3.2.0: the same lines, one for one, in English |
| `SHA256SUMS.txt` | SHA-256 digests to detect later modification |

**English text (from 3.2.0).** The app writes reasons, explanations and terminal lines in Spanish,
and that original is what the export keeps: it is the evidence, and its hash is in
`SHA256SUMS.txt`. Next to it, never instead of it, the export adds `terminal_en.log`, the columns
`name_en` and `explanation_en` at the end of `heuristics.csv`, and `reason_en` and
`data_quality_reason_en` at the end of `timeline.csv`. Existing files and columns keep their names
and order. The English text is the same phrase-by-phrase translation the screen uses, a convenience
for the reader. Rule codes in parentheses (`H1(sin_vecinas_modem)`, `H13(handover_sin_asentar)`)
are data and are the same in every language. The history CSV is unchanged.

In `cells.csv`, `role` is `SERVING` (the analysed cell), `SECONDARY` (an entry the modem declared
`SECONDARY_SERVING` in the stored sample, such as the NR leg of 5G NSA) or `NEIGHBOR` (any other
non-serving entry). `SECONDARY` is new in 3.0 and comes only from the stored `connection_state`,
never from the technology. Samples recorded before v2.10.4 have no connection state, and entries in
`NONE` or `UNKNOWN` state cannot be told apart, so they stay `NEIGHBOR` as before. Identities and all
other columns are unchanged.

To verify an extracted package on Linux or WSL:

```bash
sha256sum -c SHA256SUMS.txt
```

Every file should report `OK`. Verify a copy and keep the original ZIP unchanged. The checksum only
shows that the files match their recorded digests; it does not establish who collected them, prove
the collection time, create a legal chain of custody or prove that an IMSI catcher existed.

---

## 12. Exporting antenna history

The search field beside **EXPORT CSV** filters cells by CID, MCC, MNC, TAC, PCI, ARFCN or radio
technology. Expand a cell to see its **GPS locations**, **handovers** (incoming and outgoing routes,
frequency, confidence, state) and **technical information** (identity, radio parameters, latest
metrics, Timing Advance, verification, scores, sample count and observation range).

**EXPORT CSV** exports long-term observations. Its columns are:

```text
Timestamp, NetType, CID, MNC, TAC, MCC, DBM, Verified, SecurityScore, FailedHeuristics, Lat, Lon,
PCI, ARFCN, RSRQ, SINR, AnomalyConfidence, ApiLat, ApiLon, TA, TAUnit, TAMeters, Radio,
ServingConnection, BandwidthKHz, Bands, AdditionalPlmns, CsgIndicator, CsgIdentity, CsgName,
SecondaryCarriers, ServiceState, NetworkOperator, SimOperator, NetworkRoaming,
ObservedAtUtc, NotEvaluatedHeuristics, GpsAccuracyM, AppVersion, ExportDevice, ExportAndroid,
LocationMode, ProfileMode, ProfileLevel, ProfileScore, ProfileCoverage, ProfileAbstainReason,
ProfileAlgorithm, ProfileRevision, ProfileEvidence, ProfileLearned, ProfileHoldout, RowId,
ObservationId, ChurnCells15m, ChurnChanges15m, ChurnMotion
```

- `Lat` / `Lon` are the phone's own GPS position at the time of the observation.
- `Verified`, `ApiLat` and `ApiLon` belong to the external verification removed in 3.1.0: from
  3.1.0, `Verified` is always `PENDING` and `ApiLat` / `ApiLon` are empty. Older rows keep their values.
- `ChurnCells15m`, `ChurnChanges15m` and `ChurnMotion` (3.1.0, database schema 26) are the cell churn
  of the 15 minutes before the observation (H17, in shadow mode); empty in earlier rows.
- `Timestamp` is local time; `ObservedAtUtc` is the observation instant in UTC (ISO-8601).
- `TA` is the raw Timing Advance, `TAUnit` how it was interpreted, and `TAMeters` is empty when a
  conversion is not defensible.
- `Radio` comes from Android's cellular information, not only the status-bar label.
- `PCI` and `ARFCN` are empty when Android reported "not available". Rows recorded before this
  change (see `AppVersion`) may contain `2147483647` instead; read it as empty. Other out-of-range
  values are real readings and are kept.
- `NetType` for an NR cell is `5G NR`; the presence of NR alone does not prove standalone (SA), so
  earlier rows labelled `5G NR (SA)` mean the same thing.
- GSM has a physical identifier (BSIC) in Android, but the app does not record it; `PCI` stays empty
  for GSM.
- `FailedHeuristics` entries marked `[sub-umbral]` failed without reaching the alarm threshold; they
  are kept on purpose so false positives can be studied (shown as `[sub-threshold]` in English).
- `AnomalyConfidence` is uncalibrated analytical output, not a measured probability. It starts from
  a 0.5 % prior; the panel shows it amber from 10 and red from 30.
- `NotEvaluatedHeuristics` lists the rules that could not be evaluated (`H1;H6;H9`), or `NONE`. A
  rule listed here neither passed nor failed. Some rules carry the reason in parentheses: H3
  (`roaming`, `frontera`, `sin_sim`, `sin_servicestate`, `sin_mcc_servidora`); on a CSG cell with
  local history, H1, H2, H5, H6 and H7 (`csg`); H11 with a GPS fix older than 60 s or of unknown
  age (`fix_viejo`) or, from 3.1.0, without a known accuracy of 100 m or better (`fix_impreciso`);
  from 3.1.0, H6 on GSM, whose Timing Advance step is too coarse (`ta_gsm`), with a modem that returns
  0 without measuring TA (`ta_stub`), or while that is not yet known (`ta_sin_verificar`); from
  3.1.8, H1 with a modem that never reports neighbours (`sin_vecinas_modem`) or while that is not
  yet known (`vecinas_sin_verificar`), and H15 with same-frequency carrier aggregation
  (`agregacion`) or a PCI the modem gives to another sector of the same eNodeB
  (`emparejamiento_modem`); and,
  from 3.1.0, H12 (`retirada`, retired; a bare `H12` is a 3.0 row where it abstained) and H17
  (`sombra`, shadow mode). For example `H1(csg);H3(roaming);H9;H11(fix_viejo);H12(retirada);H17(sombra)`.
- `GpsAccuracyM` is the accuracy of the row's fix in metres; filter large values before analysing
  geometry.
- `AppVersion` is the version that recorded the row; use it to apply dataset cuts per row. From
  3.0 it also names the build: `versionName+commit`, for example `3.0.0+6bb5ed3`, so rows from
  different builds of the same version (such as the many builds of each 3.0 beta) can be separated.
  Up to 3.2.0 a `-dirty` ending meant the source folder differed from the commit when it was built;
  F-Droid removes a build helper file before building, so its builds carried it with no change in
  the code (`3.2.0+7ed48c7-dirty` is the published 3.2.0). From 3.2.1 the label is the commit alone.
  `nogit` means the commit could not be known (built without git and not from a `git archive` ZIP). The part after `+` does not change the
  version.
- `ExportDevice` and `ExportAndroid` describe the phone that made the export (manufacturer, model,
  Android version), with no personal or hardware identifier.
- `LocationMode` is `CONTINUOUS`, `INTELLIGENT` or `ADAPTIVE`: the location mode the row was observed with.
  Compare position-based rules per mode before joining data.
- `Profile*` columns hold the [local profile](#local-profile-shadow-mode-experimental) evaluation,
  independent of `SecurityScore`. `ProfileMode`: `SHADOW` or `EXPERIMENTAL_DISPLAY`. `ProfileLevel`:
  `NONE`, `LOW`, `MODERATE`, `HIGH` or `ABSTAIN` (reason in `ProfileAbstainReason`). `ProfileScore`:
  largest deviation, uncalibrated. `ProfileCoverage`: metrics evaluated / available.
  `ProfileRevision`: reference used (`SIGNAL_DBM@g<generation>:<revision>`). `ProfileEvidence`: value,
  mean, spread and deviation per metric. `ProfileLearned` / `ProfileHoldout`: learned afterwards, or
  kept for evaluation only — analyse holdout rows separately, and never mix `ProfileAlgorithm` values.
- `RowId` is the row's database id. It joins the export with the local profile's evaluations and
  with a backup; within one export it is unique.
- `ObservationId` identifies the reading the row came from. One reading can give two rows — the
  periodic or handover row and the confirmed-alarm row — with the same `ObservationId`; group by it
  to count observations rather than rows. It is empty for rows recorded before schema 24.

Columns that did not exist when a row was recorded are empty — unknown, never an assumed value.

Validate a CSV from the project directory with:

```bash
python3 tools/check_export.py path/to/export.csv
```

The validator checks the invariants the design guarantees, applies technology-specific physical-ID
ranges, and reports calendar coverage, how often each rule was evaluated and how often it failed
when evaluated (with the reasons it was `N/A`), GPS accuracy, app versions and the dataset cuts the
file crosses. On mostly benign field data, that failure rate estimates how often each rule fails
without an attack. It warns when a file joins several phones, reports readings with more than one
row and checks that `RowId` is unique.

Exports can contain precise locations, network identifiers, device information and security
observations. Redact sensitive information before sharing publicly.

### Text that a spreadsheet could read as a formula

Some CSV fields come from the network or the modem, not from the app: the network name
(`NetworkName`), the CSG name (`CsgName`), additional PLMNs, operator codes and cell identities. A
spreadsheet may treat a text that starts with `=`, `+`, `-` or `@` as a formula. Every CSV the app
writes (history, service state, forensic case, topology, Geometry and Stable-Site) therefore adds one
apostrophe (`'`) in front of a text field that starts with `=`, `+`, `-`, `@` (or their full-width
forms), with a control character such as a tab or a carriage return, or with an apostrophe.

- Plain numbers are never changed: `-95`, `-12.5` or `-3.7038` stay as they are.
- To recover the original value, remove exactly **one** leading apostrophe from a text field that
  has one. Values that already started with `'` get a second one for that reason.
- Quotes, commas and line breaks are still escaped as before; `;` inside a field is left as is.
- The database and the JSON evidence (`case.json`, forensic samples) are not changed.

This reduces the risk; it does not guarantee it. What a spreadsheet does depends on the program, its
settings and how the file is opened (double-click, import wizard, columns imported as text). Treat a
CSV from someone else with the same care as any other file.

---

## 13. Responding to a credible alert

If an event persists to `3/3` and remains concerning after reviewing its explanations:

1. **Do not panic.** It is an anomaly classification, not attribution.
2. **Preserve context.** Do not clear history, storage or the forensic case.
3. **Use Airplane Mode** if immediate disconnection is appropriate, from Quick Settings or Android's
   settings. ICdetection never turns it on by itself and requests no privileged permission; the 2G/3G
   notification has a button that opens Android's Airplane mode settings.
4. **Move to another safe location** if useful, and observe whether the anomaly follows the phone or
   stays local.
5. **Export the forensic case** once it is `READY`; keep an `INTERRUPTED` case as partial evidence.
6. **Preserve the original ZIP** and record the circumstances and actions taken.
7. **Seek corroboration** from another device, the operator, another data source or qualified radio
   analysis.

---

## 14. Privacy and evidence handling

ICdetection data may reveal locations, travel patterns, observed networks, device characteristics and
security events.

**No Internet access.** From 3.1.0 the app does not request Android's Internet permission, so the
system does not let it open any network connection: nothing it records can leave the phone except
through an export or a backup that you make. It keeps `ACCESS_NETWORK_STATE`, which only tells it
whether data goes over Wi-Fi or mobile data (several rules abstain on Wi-Fi). Earlier versions could
connect for the optional OpenCellID lookup and the optional latency probe; both were removed.

- Preserve original exports and analyse copies.
- Record the SHA-256 digest of the original ZIP.
- Do not edit files inside the original package.
- Use encrypted storage for sensitive cases.
- Redact GPS coordinates and credentials before public sharing.
- Never publish signing keys or private keystores.
- Android's automatic cloud backup and phone-to-phone transfer exclude every ICdetection file, so
  setting up a new phone does not bring the history with it. A vendor transfer tool that ignores
  Android's rules cannot be ruled out.

Formal evidential use normally requires documented acquisition, preservation of originals, an
auditable chain of custody, trustworthy time evidence, corroboration and expert interpretation.
Obtain appropriate legal and technical advice; the forensic export assists an investigation but does
not satisfy legal requirements by itself.

### Backup and restore

**Settings → Backup** saves all ICdetection data in one `.icdbackup` file: history, antennas and
their learned trust, incidents, forensic cases, Stable-Site, trips, and the language, location mode,
2G/3G alert and Stable-Site silent notice settings. A backup made before a setting
existed restores that setting's default (*Notification only* and *on*); the proxy and latency settings
of older backups are ignored (3.1.0). The file is **not encrypted** and contains your location history: keep it private. The
backup is consistent even while monitoring is running. Stable-Site episodes in a restored backup never
produce a silent notice.

**When to use it.** A backup is meant to **move the data right away**: to a new phone, or to put
it back on the same phone after a reset or reinstall. Make it just before, restore it just after.
It is not a long-term archive. Restoring a backup kept for weeks or months can cause problems:

- It **replaces everything** recorded since the backup was made; those days or months are lost.
- What the app had learned (trusted antennas, reference values, Stable-Site, trips) is as old as
  the backup. Operators change antennas and frequencies, so old trust and references can produce
  false alerts or miss real changes until they are relearned, and parts older than the rules'
  windows (for example the 30 days of H11) are ignored anyway.
- The history has a gap for the whole time the backup was stored, which matters if you analyse
  the data.
- A future version may no longer accept a backup that old (for example after a format change).
- The longer the file is kept, the longer your location history sits outside the phone.

Restoring turns the local profile's experimental option off, and references learned on a different
phone model are not used for evaluation until they expire and are relearned, or until a reset (see
[Local profile](#local-profile-shadow-mode-experimental)).

To keep data for a long time, use the **exports** (history CSV, forensic cases, topology,
geometry, Stable-Site): they are read-only and meant for analysis and archiving.

**Restore** replaces all current data. Step by step:

1. Choose a backup. It is checked without touching anything: it must be an ICdetection backup in a
   known format, made by 3.0 or later (every 3.0 beta counts), with an intact database and a
   database version not newer than the app. Backups made with an older 3.0 version are migrated when
   restored (for example schema 24 to 25); a backup made with this version (schema 25) cannot be
   restored by an older APK, which refuses it as a newer database. Backups from v2.10.x are refused even though they could
   be migrated: 3.0 data is not mixed with v2.10.x data. A database that contains
   **triggers or views** is refused as damaged (no version of the app creates them, and a trigger
   would run while the backup is opened and migrated). This is checked with a read-only query
   before the app opens the backup to migrate it, and again after the migration, before installing
   it; the backup is never edited to remove them.
2. Confirm. Monitoring stops in two phases: first no new readings are analysed and the ones
   already accepted finish, together with everything they write (history, incidents, forensic
   samples); then every remaining write finishes. If that cannot finish, the restore does not
   start and nothing changes.
3. Choose where to save a copy of your current data (for example Downloads or a cloud folder, so it
   survives uninstalling the app). If you cancel or the copy fails, nothing is replaced.
4. The app restarts and installs the backup before anything opens the database. If anything goes
   wrong before the new database is verified, including a power cut, your previous data is put
   back intact. Once it is verified it is never undone: a failed cleanup is retried at the next
   start. If the app cannot tell which state the files are in (for example, an unreadable restore
   journal), it touches nothing, keeps monitoring blocked and says the restore is pending. A
   message tells you how it ended and the name of the copy of your previous data.

**What the checks do not prove.** The SHA-256 in the backup and SQLite's `integrity_check` detect
accidental damage and a file that changed after the checksum was written. They do **not**
authenticate the backup: anyone who can edit the file can also recompute its checksum, and nothing
proves who made it or that it came from your phone. Restore only backups you made yourself and kept
private.

---

## 15. Technical limitations

Because ICdetection runs in Android user space without root:

- It cannot access raw baseband, RRC or NAS signalling.
- It cannot inspect active cellular ciphering or reliably observe IMSI disclosure.
- Timing Advance is unavailable, ambiguous or stubbed on many phones.
- Neighbour-cell reporting differs by device and operator.
- GPS can be inaccurate, unavailable indoors or throttled in the background.
- Public tower databases can be incomplete, delayed or wrong.
- Carrier aggregation and modem behaviour can make identities appear unstable.
- Operator-side lawful interception is not visible from these observations.
- A sophisticated IMSI catcher may expose no anomaly through public Android APIs.
- **One active SIM.** Android returns the cells of both SIMs, but the app reads them through the
  default subscription: a cell of the second SIM without its own MCC inherits the first SIM's, H3
  compares it with the first SIM, and with two registered cells the serving one is the first Android
  lists, in an order it does not guarantee. Dual SIM is not supported in this version.
- **Revoking the phone permission while monitoring** stops new readings without a warning: the
  screen keeps showing the last cell list.
- **Forensic storage** is capped by number of samples (20,000), not by age or size.

ICdetection provides leads, historical context and structured evidence about behaviour visible to
Android; it cannot guarantee detection.

### Wi-Fi and rule coverage

While Wi-Fi is connected, four rules abstain (`N/A`, never "passed"): **H1** (isolated cell),
**H2** (power jump), **H7** (ghost neighbours) and **H13** (signal baseline and
RSRQ/SINR fingerprint). H12 was retired in 3.1.0 and is `N/A` everywhere, Wi-Fi or not. The
isolated-cell confirmation count also restarts. All other rules keep
running, and nothing about Wi-Fi itself is scored. Each row records the abstentions in
`NotEvaluatedHeuristics`; the Wi-Fi state itself is not stored per row.

Why each exclusion exists, and how strong the reason is:

| Rule | Kind | Reason | Assessment |
|---|---|---|---|
| H1, H2, H7 | RF, neighbours | With data on Wi-Fi the modem usually stays idle on the cellular network; idle-mode neighbour reports are sparser and less frequent, which can look like an isolated cell, a power gap or weak "ghost" neighbours. | **Precaution, not validated.** The radio measurements still exist; the concern is reporting quality. |
| H13 | RF, own history | Most of the baseline is learned with the phone in connected mode; idle readings may follow a different distribution. | **Precaution, not validated.** |

Consequences: at home or at work on Wi-Fi, often for many hours, these four rules give no evidence,
so the strongest remaining signals there are H3, H6, H11, H14, H15 and H16 (when their own data is
available). H4 and H5 also depend on neighbour reports but do not abstain on Wi-Fi; that inconsistency is
documented, not changed.

**Learning from rows recorded on Wi-Fi.** A row recorded while Wi-Fi was connected is stored like
any other. If it has no failed rule (stored as `OK`) and passes the usual filters (score, age,
location), the local references — H13's signal baseline and RSRQ/SINR fingerprint, H15's RF history
and local cell confidence — can learn from it, even though some rules did not run in that cycle (the
local profile learns from every stored row anyway). "No failure recorded" therefore does not mean "every rule was evaluated": check
`NotEvaluatedHeuristics`. The Wi-Fi state is not stored per row and cannot be reconstructed
afterwards (a row listing H1, H2, H7 and H13 as not evaluated suggests it, but those rules can
also abstain for other reasons). Whether mixing Wi-Fi (idle) and mobile-data (connected) readings
shifts those references is a **limitation still to be measured**, not a quantified bias, and not a
demonstrated change in detection. There is no Wi-Fi column and these rows are not excluded.

H1, H2, H7 and H13 should only be enabled on
Wi-Fi after a specific validation — for example, logging what each would have decided on Wi-Fi in
shadow mode and comparing it with the same places on mobile data — so no rule changes until then.

### What your own data can and cannot show

- **No ground truth:** your history lets you measure how often warnings appear and study possible
  false positives, not detection. A clean history does not prove that nothing happened, and an alert
  does not prove that something did.
- **No negative control:** with one phone you cannot tell a network anomaly from a modem fault.
  Comparing with a second phone at the same place is the strongest check you can make.
- **Your coverage only:** results describe your phone, your operator and your routes; thresholds may
  behave differently elsewhere.
- **Coverage matters:** `NotEvaluatedHeuristics` shows when each rule could not run. Read a rule's
  "passed" rate together with how often it was evaluated.
- **What a row does not keep:** the reason each rule abstained (only which ones did), the age of the
  GPS fix (stale fixes are discarded before saving, but the age is not stored) and the time zone of
  rows before 3.0. The app shows these as "not stored" and never fills them in.
- **Neighbour selection before 3.0 beta (commit `6e99267`):** a secondary carrier published as
  unregistered (typically the NR leg of 5G NSA) counted as a neighbour for H1–H5, H7, H11's density
  threshold, H16, the Bayesian density factor and Stable-Site learning. Rows do not store the
  neighbour list, so the effect on past rows cannot be reconstructed and **has not been measured**;
  nothing is rewritten. Compare such rows by `AppVersion`.
- **Rows from the 3.0 betas:** several rules and learned structures changed between betas
  (trips used the civil clock, routes could cross a service gap, the service judged route familiarity
  by the current trip only, among others). Stored rows, routes, trips and terminal lines are kept as
  they were and not recalculated. Compare by `AppVersion`; [Status.md](Status.md) lists the cuts and
  [CHANGELOG.md](CHANGELOG.md) describes each change.
- **Stable-Site history:** an episode's *recorded in shadow* mark is cumulative (it stays set if any
  evaluation during the episode met the shadow conditions), while its reason, movement and site state
  belong only to its **last saved evaluation**. Topology routes are aggregates (counts, last state,
  last time), not a timeline of each handover, so an episode is linked to a route as a whole.

---

## 16. Troubleshooting

**Most rules show `N/A`.** Check the permissions, that the phone's location is on, the GPS and the
explanation next to each rule, and allow time for baselines to mature. Some measurements stay unavailable on a given
modem; H4 and H5 in particular remain `N/A` on modems that do not report neighbour identities, and
H3 without a SIM or while the service state is unknown.

**The app says *Location is off* or *no precise location*.** Android delivers cells only with the
phone's location turned on and the precise location permission granted. Nothing is recorded
meanwhile; the notice has a button to the right settings, and the terminal notes how long the gap
lasted.

**Monitoring does not start when I open the app.** You stopped it with **Stop**: it stays stopped
until you press **Resume**. After an app update, tap the notification that offers to resume.

**H13, H14 and H15 show `N/A` for a moment after a cell change.** The first reading of a new cell is
not judged until a second one confirms its PCI and channel (section 3). It lasts one reading.

**An exported file is empty or missing.** From 3.2.0 an export that fails removes the empty file it
would have left and says so; try again and keep the app open until it finishes.

**Every neighbour shows the same number** (for example `268435455`). Your modem fills neighbours with
placeholder values, as some MediaTek modems do. ICdetection reads them as unavailable, but such
devices are less reliable; see the compatibility notes in the [README](README.md).

**A rule alternates between `N/A` and `PASS`.** Its input is intermittent. Check GPS, neighbour
reporting or local history. This alone is not a threat.

**No forensic case appears.** A case starts at the first suspicious phase. Confirm that monitoring is
running and check incident history; normal observations do not create cases.

**The notification says *WRITE FAILED*.** Three history writes in a row failed: the database
rejected the rows or could not be opened, usually because storage is full. Nothing is being saved.
Free some space; the warning clears with the next successful write.

**A case is `INTERRUPTED`.** The service stopped or restarted before capture completed. The partial
case is kept honestly and is never relabelled as recovered.

**Checksum verification fails.** A file changed after export, or extraction was corrupted. Keep the
original ZIP, extract a fresh copy and verify again.

---

## 17. Responsible use

Use ICdetection only for lawful, defensive, educational and research purposes. Respect local laws,
privacy, operator terms and restrictions on network monitoring.

When reporting bugs, give enough technical detail to reproduce the issue, but remove personal
locations, credentials, tokens and unrelated third-party information.

---

**Stay observant. Verify context. Preserve evidence carefully.**

*Developed by Alexis Gómez Rodríguez.*
