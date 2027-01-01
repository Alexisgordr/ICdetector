# ICdetection — Project status

The current state of the project in one page: versions, what each release changed in the data,
known limitations and how a release is published. What changed in each release, in detail, is in
[CHANGELOG.md](CHANGELOG.md); the per-release status log up to 3.0.0-beta4 is archived in
[docs/history/status-history.md](docs/history/status-history.md).

## At a glance

| | Version | Version code | DB schema | Where |
|---|---|---|---|---|
| **Stable release** | 3.2.1 | 50 | 27 | GitHub Releases and F-Droid. Fixes and two signals under test; not a dataset cut ([CHANGELOG.md](CHANGELOG.md#321)) |
| **Previous stable release** | 3.2.0 | 49 | 27 | GitHub Releases and F-Droid ([docs/3.2.0-progress.md](docs/3.2.0-progress.md)); 3.2.1 installs over it |
| **Field campaign** | 3.2.0 and 3.2.1 | 49–50 | 27 | The stage that 3.2.0 started (`AppVersion`); 3.2.1 continues it ([IMPORTANT.md](IMPORTANT.md)) |
| **Previous campaign stage** | 3.1.x | 40–48 | 26 | Day 1 = a full reinstall of 3.1.x; closed by 3.2.0 |
| **Previous campaign stage** | 3.0.0 | 39 | 25 | Closed by 3.1.0 |
| **Last v2.10.x release** | v2.10.10 | 38 | 19 | GitHub Releases |
| **Earlier campaign stage** | v2.10.5 | 33 | 19 | Baseline of the v2.10.x stage, closed |

- **App identity:** `com.alexisgordr.icdetector`, *ICdetection*, for every release, so a newer
  version installs over an older one.
- **F-Droid:** published from 3.1.1, with a reproducible build: F-Droid compiles the tagged commit
  and publishes the signed APK from the GitHub release only if both are identical
  (`Binaries:` in its metadata). New versions are picked up from the tags (`UpdateCheckMode: Tags`);
  its store listing comes from `fastlane/` at that commit.
- **3.0 needs a clean install** from v2.10.x (export, uninstall, install), and so does **3.1.0** from
  3.0.0 (below).
- **Version code 49** is 3.2.0: every open issue that could be fixed without new field data, plus
  the findings of a full code review ([docs/3.2.0-progress.md](docs/3.2.0-progress.md)). It installs
  over any 3.1.x and migrates the history in place (schema 27).

  | Issue | What 3.2.0 does |
  |---|---|
  | #54 | One bogus GPS fix can no longer raise an alarm |
  | #51 | The first reading after a cell change is not judged until it settles |
  | #44 | The score counts one penalty per evidence group; no group alarms alone |
  | #59 | H3 fails on test and unallocated network codes |
  | #52, #55 | Motion from displacement; Stable-Site ignores sibling sectors and accepts a late precise fix |
  | #62, #63, #64, #60, #48 | *Stop*, exports, *Location is off*, the MCC/MNC field and the "observed" label behave as they say |
  | #58, #61 | Forensic export also in English; quiet 2G/3G notice during voice calls |
  | #56 | Environment bench: 12 everyday environments that must never alarm |

  **Dataset cut** for the score and most rules ([below](#dataset-cuts-in-320)). Still open: H17
  calibration (#53) and adaptive thresholds (#57), which need field data collected with this
  version, and the structure refactors of #47.
- **Version code 48** is 3.1.8: false alarms caused by a modem (#51, Galaxy S22). H15 no longer
  counts carrier aggregation on one frequency or a PCI the modem gives to another sector of the same
  eNodeB; H1 is evaluated only once the modem is known to report neighbours; multi-signal episodes
  need a strong rule other than H15 and a confidence of at least 5 %. **Dataset cut** for H1, H15
  and multi-signal episodes ([below](#dataset-cuts-in-318)). No schema or export changes.
- **Version code 47** is 3.1.7: the real fix for #49. With the location off the service re-registered
  the telephony callbacks every ~30 s until Android's per-process listener limit, and the next
  registration crashed the app in the background. No engine, schema or export changes; no dataset
  cut ([docs/3.1.7-progress.md](docs/3.1.7-progress.md)).
- **Version code 46** is 3.1.6: fixes a background crash with the location turned off on phones
  whose system delivers a null cell list (#49). No engine, schema or export changes; no dataset cut.
- **Version code 45** is 3.1.5: the GEOM panel of the main screen adapts to large text, and the
  notice inside its graph follows the app language and text size (#50). Display only.
- **Version code 44** is 3.1.4: screens adapt to large text (#50) and *Extra large* is removed
  (it did not fit; it becomes *Large*). With Large the
  cell identity row becomes a 2 × 2 grid, route cards stack their two lines, the RSRP/SINR column
  keeps its width and the metric tiles allow two-line labels. Normal looks as before. Display only.
- **Version code 43** is 3.1.3: a text size setting (Normal, Large, Extra large) for easier reading
  (#50). Display only: no rule changes, no dataset cut.
- **Version code 42** is 3.1.2: route counts on the Topology filters (ALL, LEARNED, REVIEW) and new
  store screenshots. Interface only: no rule changes, no dataset cut.
- **Version code 41** is 3.1.1: bug fixes for 3.1.0 (the first-run screen warned about data from
  another install on every clean install; the notification icon). It installs over 3.1.0 and keeps
  its data. No rule changes, so no dataset cut: the campaign continues on it.
- **Version code 40** is 3.1.0: a design update together with a security update that fixes bugs.
  It needs a **full reinstall** (export, uninstall, install, *Start from scratch*), and the campaign
  restarts on it; the 3.1.0 dataset cuts (below) explain why. From 3.1.0 the app works without
  Internet (no Internet permission; Orbot, latency detection and OpenCellID removed).
- **Version code 39** is 3.0.0. The 3.0 betas used it too, with `versionName` 3.0.0-beta1 to
  3.0.0-beta4.

## 3.0 roadmap — GitHub issue #27

Every item is implemented. The roadmap kept score weights and the alarm threshold; what it changed
is the data the rules receive and how evidence is confirmed. The later campaign cut (below) changes
how some evidence is weighed; the alarm threshold is still unchanged.

| Phase | Scope | Issues | State |
|---|---|---|---|
| 1 — Data foundations | UTC instant, evaluation coverage, GPS accuracy and app version per row; ordering by observation time; stale cycles never publish | #23 #29 #30 #25 #24 | Done |
| 2 — Correct inputs | Full-identity handovers, neighbour placeholders, one frequency/PCI validator, complete LTE band table, Timing Advance per transmitter and per unit | #19 #11 #22 #32 #21 #33 | Done |
| 3 — Confirmation and rules | Coverage gaps restart confirmation, same-eNodeB band changes, latency states, H1 pending, H14 on 5G SA | #20 #10 #26 #28 #8 | Done (H6 on NR stays `N/A`) |
| 4 — Maintenance and docs | Maintenance backlog, validation limits of the campaign | #7 #31 | Done |

Beyond the roadmap, 3.0 adds a location-mode setting, backup and restore, and a local statistical
profile in shadow mode, and it went through a review of the whole engine (rule inputs, scoring,
confirmation, local learning, geometry, the analysis cycle and the queries the engine learns from).
[CHANGELOG.md](CHANGELOG.md) describes every change.

## Dataset cuts in 3.0

3.0 data is not comparable with v2.10.x data for the rules below, and some of them also
changed between 3.0 betas. Each row records the app version and build commit that observed it
(`AppVersion`, for example `3.0.0+6bb5ed3`), so cuts can be applied per row. Every row recorded by
3.0.0 includes all of the changes below.

| Area | What changed |
|---|---|
| Ages and ordering | Exact UTC instant (#23); approximate before |
| Context columns | Time, position and service state of the moment the reading arrived (A03) |
| Location mode | Smart and adaptive rows can have fewer fresh positions (`LocationMode`); fix ages use the monotonic clock in every mode |
| Neighbours | A secondary carrier published as unregistered is no longer a neighbour (H1–H5, H7, H11, H16, density factor, Stable-Site) |
| Confirmation (all alarms) | Restarts after a signal loss or a gap of more than 2 min (#20); a held multi-signal episode no longer advances it; while H10 fails it counts on the set of ping-pong identities; without a modem timestamp only fresh deliveries count |
| H1 | Isolation streak restarts after a gap; `N/A` while pending (#20 #28); unknown freshness token is not "repeated"; `N/A` on a CSG cell with local history (campaign cut) |
| H2, H7 | Power compared only with neighbours of the same technology; `N/A` on a CSG cell with local history (campaign cut) |
| H3 | Serving cell compared with the SIM, not with the neighbours; roaming and borders are `N/A` with a stored reason (campaign cut) |
| H4 | Never subtracts points while not evaluated |
| H5 | Placeholders read as unavailable (#11); TAC compared only with neighbours of the same technology and operator; `N/A` on a CSG cell with local history (campaign cut) |
| H6, `TAUnit` | Timing Advance only from the same transmitter, range-checked; stub-zero evidence per technology and per site (#21 #33); geometric branch removed; `N/A` on a CSG cell with local history (campaign cut) |
| H8 | Data-quality flag: no points, no weight, not shown as a suspicion; its reason is still stored in the row (campaign cut) |
| H10, handover rows | Handover = change of the full serving identity (#19); a transient unreadable Cell ID is not a handover; H10 uses only a recent GPS speed; a serving change counts in the cycle that observes it (campaign cut) |
| H11 | Parser sentinels are not an RF difference; history chosen across days; `N/A` with a GPS fix older than 60 s or of unknown age, stored as `H11(fix_viejo)` (campaign cut) |
| H12 | Evaluated only on a real measurement; learning state (#26). Retired in 3.1.0: always `N/A` (see below) |
| H14 | Complete band table, same-eNodeB changes ignored, 5G SA, band context reset after a gap (#32 #10 #8 #20) |
| H15 | EARFCN 0 learnt, impossible PCIs ignored (#22); rows carrying the H15 reason stay in its history whatever else failed |
| H16 | Own recent fix at each end; no route across a service gap; incoherent only with the phone in the previous cell's zone; zones sampled across days |
| Anomaly confidence | Latency factor only when H12 fails; H6 in the RF-dominance group, damped by reputation; prior 0.5 % instead of 2 %, and no weight for H8 or H9 (campaign cut) |
| Local learning | Local confidence validates PCI/ARFCN; Stable-Site learns only from clean cycles; local profile: one evaluation per observation (schema 24) |

**Campaign cut.** Made on 3.0.0-beta4 without a new version name, in two parts. The first part
(H1–H3, H5–H8, anomaly confidence) applies to rows from builds after commit `3e67f8e`. The second
part (H10, H11 and the CSG condition of H1, H2, H5, H6 and H7) applies to rows from builds that
include commit `8f94d0e`; it was completed before Day 1, so a campaign started on such a build has
no rows before it. Rows from builds up to `0323822` have the first part only; every 3.0.0 row has
both. The scenario bench results each part changes are listed in [CHANGELOG.md](CHANGELOG.md).

The collection and storage fixes made with the second part (telephony watchdog, alarm-episode
clock, local-profile retention, export identifiers, retention clock guard, write-failure health)
change no rule and are not cuts.

## Dataset cuts in 3.1.0

3.1.0 (version code 40) changes the rules below. Rows record `AppVersion`, so the
cut can be applied per row; the commit is the one that introduces each change.

| Area | What changed | Commit |
|---|---|---|
| H12, score, anomaly confidence | H12 retired: always `N/A`, no points, no likelihood ratio. Changes only rows where latency detection had been enabled | b1de2a9 |
| H14, score, anomaly confidence | A serving reading without a channel no longer erases the known band of the same cell (#37): H14 can now be evaluated (and fail) on the next handover where it used to be `N/A` | f27d44e |
| H14, score, anomaly confidence | A reading of the same cell with an unreadable Cell ID no longer erases the base station of the known band: a band change between sectors of the same eNB stays exempt instead of failing | eecc3d7 |
| Local cell confidence | Without a valid ARFCN, a valid PCI is compared with every PCI learned for the cell (#38): a reading without a channel can now mark a mature cell `CHANGED` (and, with a failed H11 or H16, an alarm candidate) | c866e46 |
| H11, score, anomaly confidence | H11 uses the fix only with a known accuracy of 100 m or better (#46); otherwise `N/A`, stored as `H11(fix_impreciso)` | cb1951d |
| `TAUnit`, H6, score, anomaly confidence | Timing Advance stub detection uses a window of the last 200 readings per technology instead of a one-way mark (#43): a stray non-zero value no longer makes an always-zero modem count as measuring, so more rows are `STUB_ZERO` and H6 is `N/A` there | 60df718 |
| H6, score, anomaly confidence | H6 is `N/A` while the Timing Advance of the technology has no verdict yet (`H6(ta_sin_verificar)`, #43): a strong cell at TA 0 before the stub detection decides no longer fails; `STUB_ZERO` rows say `H6(ta_stub)` | 94d4b1e |
| H6 on GSM, score, anomaly confidence | H6 is `N/A` on GSM (`H6(ta_gsm)`): index 0 means closer than 554 m, not 0 m, so a strong GSM cell at index 0 no longer fails (#47e). LTE and NR rows do not change | 07359c1 |
| Anomaly confidence only | H1's likelihood ratio is no longer damped by neighbour density (#45), only by reputation: with H1 failing it was always halved. Score and alarms unchanged | 9945ef8 |

## Dataset cuts in 3.1.8

3.1.8 (version code 48) changes the rules below, from commit `6fee17b` (2026-11-04). Rows record
`AppVersion` (`3.1.8+<commit>`), so the cut can be applied per row. Reported in #51 (Samsung
Galaxy S22, Android 16, 226-10, 5G NSA); details in [docs/3.1.8-progress.md](docs/3.1.8-progress.md).

| Area | What changed | Commit |
|---|---|---|
| H15, score, anomaly confidence | A PCI that is a secondary carrier of the same reading on the same channel (carrier aggregation on one frequency) is not counted as alternation: `H15(agregacion)` | 6fee17b |
| H15, score, anomaly confidence | A PCI that the modem also gives, on the same channel within 48 h, to another sector of the same eNodeB is not counted: `H15(emparejamiento_modem)` | 6fee17b |
| H1, score, anomaly confidence | H1 is evaluated only when the modem reports neighbours (window of 200 deliveries per technology). `N/A` with a modem that never does (`H1(sin_vecinas_modem)`) and while that is not yet known (`H1(vecinas_sin_verificar)`), also on a fresh install until the first neighbours arrive | 6fee17b |
| Multi-signal episodes, score, alarms | An episode needs a strong rule other than H15 (H1 and H4 are weak) and an observation with an anomaly confidence of at least 5 % to start or renew | 6fee17b |
| Display only | Notification *Repeated warning (3/3): network anomaly*, main screen *PERSISTENT ANOMALY (3/3)*, incident state *PERSISTENT* (`CONFIRMED` in the data) | 6fee17b |

## Dataset cuts in 3.2.0

3.2.0 (version code 49, database schema 27) was built in seven phases; each row gives the commit
of its phase. Rows record `AppVersion` (`3.2.0+<commit>`), so each cut can be applied per row.
3.2.0 ends the data stage that started with 3.1.0: its rows are not comparable with 3.1.x for the
areas below. Details in [docs/3.2.0-progress.md](docs/3.2.0-progress.md).

| Area | What changed | Commit |
|---|---|---|
| Stored coordinates, H11, H13 zone, H16, Stable-Site, motion | A GPS fix that jumps more than 2 km from the last accepted one is not accepted on its own unless that one is 2 min old or less; it waits for a second, distinct, coherent fix. More than 25 km with no cell change needs three fixes over 30 s. Before, any jump was accepted if the last accepted fix was old enough (#54) | 2ce67da |
| H11, score, anomaly confidence | H11 does not use a fix accepted with no earlier fix to compare with: `N/A`, stored as `H11(fix_sin_confirmar)` (#54) | 2ce67da |
| Alarms, incidents | A suspicion in which only H11 and/or H16 failed advances its three-reading confirmation only with a new GPS fix; the same fix read again neither advances nor breaks it (#54) | 2ce67da |
| Local trust (`GEOMETRY`), forensic observations | Follow from H11: no contradiction and no `ICD-OBS` case from a single rejected fix (#54) | 2ce67da |
| Stable-Site (shadow) | The site context of a reading is taken only from a fix of 60 s or less | 2ce67da |
| H13, H14, H15, local trust (`PCI`, `ARFCN`), forensic observations | Settle gate (#51): the first reading after a Cell ID change, or after a change of PCI or channel on the same cell, is not judged by these rules unless the (channel, PCI) pair is already known for the cell or a second reading repeats it. `N/A`, stored as `H13/H14/H15(handover_sin_asentar)` or `(rf_sin_asentar)`. After three readings or 30 s without two equal readings the rules run on raw readings again | 5b6ab76 |
| H11 | In an unsettled reading only the position is judged; its PCI and channel are not compared with the stored ones (#51) | 5b6ab76 |
| H13 (power history), RF fingerprint, H15 history, sibling pairs, local trust evidence, previous-cell history | Rows whose RF did not settle (`rf_settled = 0`, schema 27) are not read as RF evidence. The row itself is still written (time, Cell ID, position, churn) | 5b6ab76 |
| H13 | The power history is per carrier: only rows on the channel of the reading count, and the 200 newest rows are taken inside the zone, not before the distance filter | 5b6ab76 |
| H14 | The band context and the "signal was falling" trend come only from settled readings, and the trend is per cell (alternating powers of two cells no longer read as a fall). H14 can now fail on modems that show the mixed reading; before, the mixed reading made the next one look like the same site | 5b6ab76 |
| History rows written before 3.2.0 | One-off repair on upgrade to schema 27: rows with the mixed-reading pattern are flagged `rf_settled = 0` (166 in the author's backup of 2026-12-28) and the coordinates of bogus GPS fixes are removed (7 rows, the five field cases of #54). Nothing is deleted | 5b6ab76 |
| History | A second row is written when the reading after a handover settles, so the correct PCI and channel of the new cell are stored at once | 5b6ab76 |
| H3 | A serving MCC that no SIM can roam onto (001 test, 999 private, 000, 002-199, 800-899) fails H3 whatever Android says about roaming and whatever the neighbours announce: stored reason `Inconsistencia MCC: servidora 001 es un código de pruebas o no asignado (SIM 226)`. Before, `H3(roaming)` or `H3(frontera)`. Still −30: alone it does not alarm. A SIM of the same test network passes as before (#59) | 0ecac33 |
| H17 (shadow), `ChurnMotion` | Motion comes from the displacement in the 15-minute window (fixes of 100 m or better; second-largest distance from the median point; `MOVING` above 300 m), not from the speed of the last fix. `STILL` needs fixes over half the window and one in the last 5 minutes; otherwise `UNKNOWN`. Values before and after 3.2.0 are not comparable (#52) | 0ecac33 |
| Stable-Site (shadow): motion | `MOVING` needs the same sign in two fixes in a row (speed of 2.5 m/s or more, or distance from the start of the window); the static test ignores one outlier fix and needs two slow-speed samples to be refused. New reasons `MOVEMENT_SPEED` and `MOVEMENT_DISTANCE` in `site_motion_days` and the episodes (#52, #55) | 0ecac33 |
| Stable-Site (shadow): trigger | No trigger for a sibling sector (same operator, tracking area and eNodeB) of a cell established at the site, if the candidate has clean history on 3 earlier days: reason `SIBLING_SECTOR_KNOWN_AT_SITE` (#55) | 0ecac33 |
| Stable-Site: silent notice | An episode opened without a fix of 50 m or better can be notified if, within 5 minutes and with the episode still open, a precise fix inside the error circle of the starting fix confirms the mature site (#55). Enforcement stays disabled | 0ecac33 |
| Local trust | The cached evidence is refreshed when the PCI or the channel of the reading changes, not only the identity: the reconfiguration candidate is the one of the reading being judged | 0ecac33 |
| H13 (RSRQ/SINR fingerprint) | The 200 rows of the fingerprint are taken inside the zone, like the power history; before, the newest 200 of the cell were taken first, so a cell with many rows at one place was not evaluated anywhere else. The carrier filter of the power history is also applied before that limit | fc4cc77 |
| H13, H14, H15 on modems that repeat a timestamp | The settle gate treats a reading with different data as a new reading whatever its timestamp, and a wait ends after 30 s even if the timestamp never changes | fc4cc77 |
| Stored coordinates | The back-fill of a row without position takes the newest row of the cell that is not later than the fix: one row stamped in the future no longer blocks its cell | 0ecac33 |
| Retention | With more than 25 % of the history due, the oldest 5 % is deleted per maintenance run instead of skipping for ever; the other age-based tables wait for the normal prune. `site_cell_events` is kept 1 day (was 14) | 0ecac33 |
| `SecurityScore`, `isSuspicious`, alarms, incidents | One decision model (#44): inside each evidence group (RF dominance H1 H2 H6 H7 H13 H14; mobility H10 H11 H15 H16; weak identity H4 H5) only the largest penalty is subtracted; H3 adds on its own. Before, every failed rule was subtracted. Scores of readings with two failed rules of one group are higher than in 3.1.8 and are not comparable. The anomaly confidence does not change (it already used these groups) | a7dcc21 |
| H11 | Penalty capped at 30 (was 10 to 65): H11 alone leaves the score at 70, not suspicious. With evidence of another group, or through local trust (established cell whose PCI or channel changed), it alarms as before | a7dcc21 |
| Alarms | No rule and no group can cross the threshold alone: an alarm by score needs two kinds of evidence. A dominant cell with dead neighbours (H2 + H7, 75) and a forced band downgrade with a power pull (H2 + H7 + H14, 75) no longer alarm on their own; both left the adversarial bench. In the author's history up to 2026-12-28 (9,134 rows) the only rows this changes are the two false H11 alarms | a7dcc21 |

## Known limitations and open items

- **H9 (ciphering)** is reserved and always `N/A`: Android does not expose the modem's ciphering
  state to regular apps. **H12 (latency)** is retired from 3.1.0 and always `N/A`.
- **H3 near borders** can fail when your operator's foreign partner is configured as non-roaming and
  no neighbour reports its MCC; see the [MANUAL](MANUAL.md#8-main-heuristic-families).
- **Updating from 3.1.x clears a few stored positions (from 3.2.0).** The migration to schema 27
  removes the coordinates of rows that look like the trace of a bogus GPS fix: one or two located
  rows more than about 5.5 km from the rows before and after, written on a cell known at the place
  left. It is a judgement, not a proof: a real trip that stayed on one large (rural) cell and left
  only one or two located rows loses those coordinates too, and they cannot be recovered. The rows
  themselves are kept. To keep the original positions, make a backup in the app before updating
  from 3.1.x. It runs once; a phone already on schema 27 is not touched again.
- **The signals under test (from 3.2.1)** are not validated: they have been replayed over one
  phone's history and never tested against real equipment. They need history of the real cell, and
  no test on a device covers their notification. What the app sees and does not see of a documented
  adversary is in [docs/devilray-coverage.md](docs/devilray-coverage.md): none of the variants
  reproduced on the test bench reaches an alarm.
- **A settle wait that expired is stored as settled (from 3.2.0).** When the wait for a second equal
  reading gives up, the row is evaluated on the raw reading and stored with `rf_settled = 1`, so
  rules that learn from the history can learn from a reading that was never confirmed. From 3.2.1
  the signals under test do not judge such a reading, but they still read those stored rows. To be
  fixed with the next dataset cut (#68).
- **A position fix older than the reference (from 3.2.0)** that lies next to it is accepted and
  becomes the reference, which can then move back in time. To be fixed with the next dataset cut
  (#68).
- **A transmitter that is only strong (from 3.2.0).** A cell much stronger than everything around
  it, with a coherent identity and nothing else wrong, scores 75 and does not alarm: RF dominance is
  one kind of evidence, and an alarm needs two. It is shown in amber with its reasons. From an app
  without root this picture cannot be told from a festival antenna or from standing under a macro
  cell; two scenarios of the adversarial bench left it for this reason.
- **The first reading after a cell change (from 3.2.0)** is not judged by H13, H14 and H15 unless
  its channel and PCI are already known for the cell: those rules answer one reading later (about
  3 s with the screen on).
- **GPS jumps (from 3.2.0).** After a real trip with the GPS off, the coordinates arrive with the
  second fix. A GPS that stays on a wrong solution for several fixes in a row is still accepted.
- **H17 motion (from 3.2.0)** is `UNKNOWN` more often indoors, where most fixes are worse than
  100 m.
- **Multi-signal episodes from 3.1.8** need an observation with an anomaly confidence of at least
  5 % to start. No single rule reaches it (H3 alone gives 4.3 %), so sub-threshold failures of single
  rules in separate observations no longer open an episode; the value is to be calibrated with
  field data.
- **H1 from 3.1.8** abstains in a truly rural area with no neighbours on three base stations in a
  row (the same picture as a modem that never reports them), and on a fresh install until the first
  neighbours arrive.
- **H6 on 5G NR** stays `N/A`: Android's NR Timing Advance has no defensible distance conversion yet.
- **H16 in Smart and Adaptive location modes** is mostly `N/A`: it needs a recent fix at both ends of
  a handover.
- **MediaTek modems** that fill neighbours with placeholder values are outside the supported set;
  3.0 reads those values as unavailable, but the devices remain less reliable.
- **Stable-Site** runs in shadow mode only: it never changes a score or an alert.
- **Local profile** runs in shadow mode; its option only displays. It is not validated, its levels
  are uncalibrated, a transmitter present while it learns becomes normal and slow multi-day drift is
  only slowed. Widening its role needs the evidence listed in the
  [MANUAL](MANUAL.md#local-profile-shadow-mode-experimental).
- **No rule alone alarms.** H3, H11 and H15 at their maximum leave the score at 70, on the alarm
  boundary, and from 3.2.0 the same holds for every group of rules; whether that is right will be
  reviewed with field data.
- **Femtocells (CSG)** are exempt from H1, H2, H5, H6 and H7 only after 10 rows on 2 days of local
  history, so a legitimate femtocell can alarm on its first day. After that its rows are clean, and
  nothing stops it from reaching `ESTABLISHED` or teaching Stable-Site as a serving cell. Both will
  be reviewed with field data.
- **Android 12 or later** is required (minSdk 31): there is no fallback for the telephony callbacks
  on Android 10 and 11.
- **One active SIM**; dual SIM is not supported. **Revoking the phone permission** while monitoring
  stops readings without a warning. See [MANUAL → Technical limitations](MANUAL.md#15-technical-limitations).
- **Forensic storage** has only a sample cap (20,000); an age or size cap is left for after the
  campaign.
- **Retention after a long pause.** When monitoring restarts after more than about 30 days, more
  than 25 % of the history is due at once. It is deleted in daily parts (the oldest 5 % per
  maintenance run), so it takes from a few days to about a month to catch up; until 3.1.8 it was
  never deleted again.
- **No ground truth, no negative control, limited coverage** — see
  [README → What the field campaign can and cannot show](README.md#-what-the-field-campaign-can-and-cannot-show).

## Quality checks

Run by CI on pull requests to `main`, on `main` and on release tags:

- JVM unit tests (`testDebugUnitTest`), Android lint and the release build.
- Instrumented storage, migration and backup tests on an emulator (schemas 15–19 → 20 and every
  later step up to 25; backups from schemas 23 and 24 restored on 25), including the 3.1.0 checks:
  WAL backups, a database from a newer version and the monitoring-stopped notice. The 25 → 26 step
  is tested with SQLite in the JVM (`SchemaV26MigrationTest`).
- The 25 → 26 and 26 → 27 steps, and the one-off repair of earlier rows that comes with 27, are
  tested with SQLite in the JVM (`SchemaV26MigrationTest`, `SchemaV27MigrationTest`); the repair was
  also run on a copy of a real 3.1.8 database.
- The scenario benches: everyday environments that must never alarm (`EnvironmentScenarioTest`,
  through the service's own decision chain) and the benign and adversarial scenarios of
  `ScenarioTest`. Both are synthetic.
- `tools/check_export.py` regression tests, SQL affinity and query-plan checks, `when` exhaustiveness.

## Publishing 3.2.1

State on 2027-01-01: the release build, the JVM unit tests and lint pass on the author's machine;
the unit tests, lint, the release build and all the instrumented tests pass in CI (pull request
#71); the signed build is installed over 3.2.0 with its real history, and resuming from the notice
after a reboot and Stop / Resume were checked by hand.

1. Merge the `ICdetection-v3.2.1` branch into `main` as it is (no squash: each file keeps its own
   description).
2. In the author's fork of `fdroiddata`, add the build of version code 50 pointing at that exact
   commit. F-Droid's pipeline builds the APK from it.
3. Take the APK that pipeline built and sign it on the author's machine. The published APK is then
   the one F-Droid builds, byte for byte, which is what its reproducible-build check compares. The
   signing key never leaves that machine and no signing script lives in this repository.
4. Tag `v3.2.1`, create the GitHub release and attach the signed APK as `ICdetection-v3.2.1.apk`
   (the name F-Droid expects). The store notes are in `fastlane/metadata/android/*/changelogs/50.txt`.
   The tag is the step that cannot be undone: F-Droid follows the tags of this repository.
5. Issues: #68 stays open for its engine findings (points 1 to 5 and 7, and the ones added by the
   review of 3.2.1); #69 stays open until the `heuristics_en` column; #67 and #70 as they are.

## Publishing 3.2.0

State on 2026-12-28: the release build, the JVM unit tests and lint pass on the author's machine,
and the signed build was installed over 3.1.8 with its real history. The instrumented tests have not
run yet; they run in CI when the branch is pushed.

1. Push the `3.2.0` branch **without a tag** and let CI run the instrumented tests.
2. **Do not tag a beta.** F-Droid follows this repository with `UpdateCheckMode: Tags` and no tag
   filter: any tag whose build has a version code above the published one is picked up and built
   for everyone, and a pre-release mark on GitHub does not change that. A beta is handed to its
   testers as a signed APK, with its SHA-256, outside the tags.
3. For the release: merge to `main`, tag `v3.2.0`, create the GitHub release and attach the signed
   APK as `ICdetection-v3.2.0.apk` (the name F-Droid expects; signing stays on the author's
   machine). The store notes are in `fastlane/metadata/android/*/changelogs/49.txt`.
4. Close #44, #48, #51, #52, #54, #55, #56, #58, #59, #60, #61, #62, #63 and #64; update #47 (what is
   left are the structure refactors) and leave #53 and #57 open.

## Publishing 3.1.8

1. Push `main` (a fast-forward from the `ICdetection-v3.1.8` branch), let CI pass, create the GitHub
   release `v3.1.8` and attach the signed APK (`ICdetection-v3.1.8.apk`). It installs over any 3.1.x; coming from 3.0.0 a full reinstall is
   still required. F-Droid picks the tag up by itself.
2. The store notes for 3.1.8 are in `fastlane/metadata/android/*/changelogs/48.txt`. They list each
   version from 3.1.2 to 3.1.8, because F-Droid only shows the notes of the newest one.

3.1.0 (tag `v3.1.0`, commit c8f06a5), 3.1.1 (`v3.1.1`, 8ec6f29), 3.1.2 (`v3.1.2`, 0e8f8fa) and 3.1.3
(`v3.1.3`, 71dc571), 3.1.4 (`v3.1.4`, ec03766), 3.1.5 (`v3.1.5`, 68a1a5a), 3.1.6 (`v3.1.6`,
2c4a180) and 3.1.7 (`v3.1.7`, 84247bf) were published the same way, with their store notes in
`40.txt` to `47.txt`.
3. Close the issues resolved in 3.1.0 ([docs/3.1.0-progress.md](docs/3.1.0-progress.md) lists them
   with their commits); #44 stays open.
4. Restart field collection on 3.1.0 and test it on more devices.
