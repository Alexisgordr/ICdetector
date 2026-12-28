# ICdetection cheat sheet: the rules on one page

A quick reference to what each rule watches, how many points it takes and when it abstains.
Values match the 3.2.0 code. For the full explanation, see [MANUAL.md](MANUAL.md).

## The idea in three sentences

An app cannot see an attack, only its effects. Each rule watches something an IMSI catcher has to
do to succeed: pull the phone in, take on an identity, push it down to a weaker network, or keep it
attached. Several rules look at the same step from different angles, so when one goes blind
another one keeps watching.

## How an alarm is reached

1. **Every cycle starts at 100 points.** Rules that describe the same fact form a group, and from
   3.2.0 **only the largest penalty of each group is subtracted** (until 3.1.8 every failed rule
   was subtracted on its own):
   - **RF dominance:** H1, H2, H6, H7, H13, H14
   - **Mobility:** H10, H11, H15, H16
   - **Weak identity:** H4, H5
   - **Independent:** H3 (adds on its own)
2. **A cycle is suspicious below 70.** That takes at least 31 points, and no rule and no group can
   take more than 30: it always needs **two different kinds of evidence**. H11 used to reach −65 on
   its own; from 3.2.0 it is capped at −30. A strong cell with dead neighbours (H2 + H7) is one
   fact: 75 points, shown in amber, no alarm.
3. **It has to repeat for 3 consecutive cycles** before the alarm (*Repeated warning (3/3)*). It
   means the symptoms persisted, not that an attack is proven. A single spike is
   not enough. The streak restarts after a loss of service or a gap of more than 2 minutes.
4. **A rule that cannot evaluate says `N/A` and names the reason**, for example `H11(fix_viejo)`.
   From 3.2.0 the first reading after a cell change is not judged by H13, H14 and H15 until a
   second reading repeats its PCI and channel (`handover_sin_asentar`, `rf_sin_asentar`), unless
   that pair is already known for the cell: some modems deliver the new Cell ID with the previous
   cell's radio data for one reading.
   `N/A` does not mean "all clear": it means "I could not check". The reasons are stored in
   `NotEvaluatedHeuristics`.
5. **The Bayesian probability uses the same groups.** Alongside the score, the app computes a
   threat probability (prior 0.5 %, capped at 95 %) in which only the strongest rule of each group
   counts. From 3.2.0 the score and the probability share one grouping table.
6. **Damping applies to the probability, not to the points.** H2 and H7 weigh less where few
   neighbours are visible, and H1, H2, H6 and H7 weigh less on cells with a long clean history.
   (H1 is not damped by density from 3.1.0: it only fails with no neighbours, so density always
   halved it.)
   No other rule is ever damped.
7. **Multi-signal episodes.** Sub-threshold failures of two rule families on the same cell within
   90 s can mark it suspicious (score 69). From 3.1.8 one of the rules must be a strong one other
   than H15 (H1 and H4 are weak), and the observation that opens the episode needs a threat
   probability of at least 5 %.

> **In one sentence:** two different symptoms at the same time, for three cycles in a row.

## The 17 rules, by attack step

### 1. Pull in: the catcher has to "shout louder" than the real towers

| Rule | What it watches | Points | When it abstains (`N/A`) |
|---|---|---|---|
| **H1** Isolated cell | No neighbours at all and serving signal ≥ −80 dBm, confirmed over 3 deliveries | −15 | Wi-Fi on, CSG cell, still confirming, a modem that never reports neighbours (`sin_vecinas_modem`), or while that is not yet known (`vecinas_sin_verificar`) |
| **H2** Power jump | Serving ≥ −75 dBm and more than 35 dB above the strongest neighbour of the same technology | −20 | No same-technology neighbour, Wi-Fi on, or CSG cell |
| **H6** Timing Advance | TA puts the tower 100 m away or closer, with signal ≥ −60 dBm | −15 | No TA or unknown TA unit (never on NR), CSG cell, GSM (`ta_gsm`), a modem that returns 0 without measuring (`ta_stub`), or while it is not yet known whether the modem measures TA (`ta_sin_verificar`) |
| **H13** Signal baseline | The cell is much stronger than its own history at this spot **on the same channel**: ≥ 18 dB and ≥ 3σ above the mean (and above its P99 with ≥ 20 samples), with signal ≥ −95 dBm | −12 / −18 / −25 | Wi-Fi on, cell not yet trusted (5 clean observations on 2 days), fewer than 5 samples within 500 m, or reading not settled |
| **H13** RSRQ/SINR branch | RSRQ and SINR both far from the cell's fingerprint. Only counts if the power branch did not fail | −15 | Fewer than 30 samples within 1 km in 90 days |

### 2. Identity: the catcher has to pose as an operator

| Rule | What it watches | Points | When it abstains (`N/A`) |
|---|---|---|---|
| **H3** MCC vs SIM | The serving network claims a different country from the SIM, with no roaming and no neighbour sharing that country. From 3.2.0 a test or unallocated country code (001, 999, 000, 002–199, 800–899) fails whatever the roaming flag and the neighbours say | −30 | Roaming, border (a neighbour shares the MCC), no SIM, or no service state |
| **H4** MNC count | More than 4 different operators (MNC) around | −15 | No MNC on the serving cell or the neighbours (LTE/NR neighbours do not report it, so in practice it works on 2G/3G) |
| **H5** TAC deviation | The serving TAC matches none of the same-operator, same-technology neighbours | −20 | No such neighbours with a TAC (common on LTE/NR, where neighbours only expose PCI, EARFCN and power), or CSG cell |
| **H15** RF identity | The same Cell ID keeps alternating between two PCIs on the same carrier, recently and repeatedly | −30 | Fewer than 4 observations of the cell, the other PCI is a same-frequency secondary carrier of the same reading (`agregacion`), or the modem gives that PCI to another sector of the same base station (`emparejamiento_modem`) |

### 3. Push down: the catcher wants a weaker network

| Rule | What it watches | Points | When it abstains (`N/A`) |
|---|---|---|---|
| **H14** Band downgrade | Moved from a high band to a sub-GHz band (LTE→LTE or NR→NR) while the old signal was ≥ −90, the new one is ≥ −95 and not weaker, and the signal was not fading | −25 | No previous band, a change between LTE and NR, the same base station (LTE), or reading not settled |
| **2G/3G notice** | Warns that the phone is on a legacy network. From 3.2.0, during a voice call it is a quiet notice that says so (calls without VoLTE fall back on every call), and a full one if the phone is still on 2G/3G a minute after the call | No points | Modes: OFF, NOTIFY (default), NOTIFY_SOUND. Always logged |

### 4. Keep the phone: moving, bouncing or appearing where it should not

| Rule | What it watches | Points | When it abstains (`N/A`) |
|---|---|---|---|
| **H7** Ghost neighbours | Serving ≥ −65 dBm while every same-technology neighbour looks dead (≤ −110) | −25 | No same-technology neighbour, Wi-Fi on, or CSG cell |
| **H10** Ping-pong | 3 or more cell changes within 10 s while not moving fast (< 8 m/s) | −25 | No GPS speed |
| **H11** Geographic | You are far from where this cell was seen before (≥ 2 records and ≥ 30 % of them); more points if PCI or channel also differ | −10 to −30 (capped from 3.2.0) | No GPS fix ≤ 60 s (`H11(fix_viejo)`), accuracy unknown or worse than 100 m (`H11(fix_impreciso)`), a position resting on one fix with no other to back it (`H11(fix_sin_confirmar)`), or no located history |
| **H16** Transition coherence | One handover is physically impossible: you barely moved (≤ 1 km), but the two cells were learned ≥ 10 km apart and you are in the old cell's zone | −15 | Handover longer than 120 s, missing fix ≤ 10 s at either end, accuracy worse than 75 m, or fewer than 4 learned positions per cell |

H16 shows each handover result for 20 s, then returns to `N/A` until the next handover. It only gets
regular coverage with **Continuous** GPS mode.

### 5. Rules that never take points

| Rule | What it is for |
|---|---|
| **H8** Data quality | Flags a channel (ARFCN) outside the 3GPP tables: the modem is reporting badly, not an attack |
| **H9** Ciphering | Reserved. Always `N/A`, because Android does not expose the modem's ciphering state |
| **H12** Latency + RF | Retired in 3.1.0 with the latency probe (it needed an Internet connection). Always `N/A` |
| **H17** Cell churn | Shadow mode (3.1.0): distinct cells and changes over 15 min, with motion, stored in every row. From 3.2.0 the motion comes from how far the phone moved in those 15 min (more than 300 m = moving), not from the speed of one GPS fix. Always `N/A` until calibrated |

> **Remember:** H2 (against the neighbours, now) and H13 (against the cell's own history) look at
> power from different references. H1 (no neighbours) and H7 (neighbours crushed) split the
> neighbour cases between them. H10 counts how often you change cell; H16 checks whether one change
> makes sense.

## Learning layers (no points)

- **Reputation:** a long clean history (trust score ≥ 60 or ≥ 80) damps H1, H2, H6 and H7 in the
  probability. It never damps H3, H11, H13, H14 or H15.
- **CSG exemption** (femtocells): H1, H2, H5, H6 and H7 are skipped only when that full cell
  identity already has local history (10 observations on 2 different days).
- **Baselines use a sliding window:** H13 power reads the 200 most recent clean rows of the cell
  (30 days) and keeps those within 500 m; the RSRQ/SINR fingerprint reads 200 (90 days) and keeps
  those within 1 km. Nothing is deleted: the window only limits what goes into the calculation.
- **Stable-Site:** learns which places are stable in your routine. **Shadow mode**: it records, but
  never changes the score. From 3.2.0 another sector of a base station already known at the place
  does not count as a new cell.
- **GPS jumps (3.2.0):** a fix more than 2 km from the last one is not used until a second fix
  confirms it, and a suspicion that rests only on the position (H11, H16) needs a new fix for each
  of its three cycles.
- **Local profile:** compares each cell with its usual behaviour and marks deviations at 2, 3 and
  4σ. Also **shadow mode**, and its thresholds are **not calibrated yet**.

## What the app cannot see

- **Ciphering and signalling.** Android does not let an app read network messages. For example,
  the TAU/Attach rejects an LTE catcher uses happen before authentication and never reach the app.
- **A passive catcher** that only listens and does not transmit: nothing measurable changes.
- **A transmitter that is only strong.** A cell far stronger than everything around it, with a
  coherent identity and nothing else wrong, is one kind of evidence (RF dominance): from 3.2.0 it
  scores 75, shows in amber with its reasons and does not alarm until a second kind of evidence
  appears. From an app it cannot be told from a festival antenna or from standing under a mast.
- **An attack that copies a real cell well** (same PCI, EARFCN and similar power) and lasts only
  briefly: it may not complete the 3 cycles.
- **What the phone does not report.** Each manufacturer exposes different data; that is why `N/A`
  and H8 exist.
- **On 5G SA** the subscriber identity travels concealed (SUCI), so classic IMSI capture no
  longer works.

> **In one sentence:** ICdetection is a symptom detector, not a guarantee. If it does not fire, that
> does not mean nothing is there; it means it saw no symptoms.
