# ICdetection and the Devilray study: what the app sees and what it does not

*State of version 3.2.1. This page is kept honest on purpose: where something is not validated, it says so.*

The Devilray study (Oh, Kim et al., arXiv 2605.19232, 2026) took a commercial fake base station,
derived 2,592 variants of its behaviour from it and from the 3GPP specifications, and ran them
against seven detectors. Every one of them had blind spots.

ICdetection was not part of that study. Its main variants were reproduced on the app's own test
bench, and the result is the first thing to know:

> **None of the variants reproduced on the test bench reaches an alarm in ICdetection today.** Some
> leave a notice below the alarm threshold; most leave only the stored row. What 3.2.1 adds are
> two signals *under test* that see two of those variants and do not score.

Not all 2,592 configurations were reproduced: the table below groups them by what the transmitter
does, and says for each group how it was checked. The rows marked "simulated" are the ones run.

That is not a surprise and not specific to this app. ICdetection runs without root: it sees what
Android's public API gives (the identity of the serving cell, its channel, bandwidth, power and
quality, the neighbours, the service state and the position) and nothing of the signalling. The
study's adversary is built to look normal in exactly those fields.

## How to read the table

- **Visible without root** — whether Android's API can give an app anything that differs from
  normal. Whether a given phone really delivers it is another matter: bandwidth, neighbour
  identities and timing advance depend on the modem, and the app abstains where they are missing.
- **The app today** — *alarm*, *notice* (below the alarm threshold, with its reason), *under test*
  (computed and recorded, not scored; with "Notify signals under test" on, a silent notification
  and an observation forensic case with the 60 s before and after), or *nothing*.
- **Checked by** — *simulated* (a scenario on the JVM test bench, no radio), *replayed* (run over
  the author's real history, which contains no known attack, so it measures false notices and
  nothing else), or *tested* (against real equipment).

| # | What the transmitter does | Visible without root | The app today | Checked by | What is missing |
|---|---|---|---|---|---|
| 1 | Copies a real cell and changes only the tracking area (TAC), so the phone identifies itself | Yes | Under test | Simulated; replayed, no false notice. Not tested | A test on LTE equipment |
| 2 | Copies a real cell with a transmitter of another bandwidth | Yes, on LTE and if the modem reports it | Under test | Simulated; replayed, no false notice. Not tested | A test on LTE equipment |
| 3 | Invented identity: takes the phone for a few seconds and lets it go | In part: one reading, sometimes none | Nothing | Simulated | A sequence rule, in shadow first (#67) |
| 4 | Takes the phone with little extra power | In part | Nothing: the power rules ask for more, on purpose | Simulated | Evidence that does not depend on power (#67, Stable-Site) |
| 5 | Jams the real cell, then appears | In part | Notice in some cases | Simulated | Recording the intervals without service |
| 6 | Rejects the registration and leaves the phone without service | Only the loss of service, not its cause | Nothing | Not simulated | Recording the intervals without service |
| 7 | Redirects the phone to 2G | Yes | Notice (configurable, with sound) | Not against real equipment | Linking the downgrade to the cell seen just before |
| 8 | Acts on a fraction of the phones, or on chosen ones | No: one phone cannot see what happens to the others | Nothing | — | Out of reach from a single device |
| 9 | Releases the phone silently | No: the message is not visible; only the short visit is | Nothing | — | Same as 3 |
| 10 | Varies the timing advance to look like several sites | Hardly: Android reports it partially | Nothing on LTE | — | Probably out of reach |
| 11 | A perfect copy: real identity, TAC, channel and bandwidth | No | Nothing | — | Out of reach without root |

## What does not depend on the study

The study's adversary is the hard case. The rules that were already in the app (H1 to H17, local
cell trust, the gates that wait for a settled reading and a confirmed position fix) look for
cruder behaviour: an isolated cell with no neighbours, a cell far stronger than everything around
it, a jump in power on a known cell, an impossible position. None of that has been tested against
real equipment either. "Not validated in the field" applies to the whole app, and the README says
so.

## Limits of what has been measured

- Evaluated: ICdetection 3.2.1 (the engine is that of 3.2.0, unchanged).
- One phone, one city, one operator, about seventy days.
- No known attack in that history. "No false notice" is all it can show.
- Simulated means the logic answers as intended to inputs written by hand. It says nothing about
  what a real modem delivers when a real transmitter is near.
- The study was read through an automatic text extraction; details of its tables may be wrong here.

## Reproducing it

All of it runs on the JVM, with `./gradlew testDebugUnitTest`:

- `AdaptiveAdversaryScenarioTest` — the study's variants against the engine as it is (rows 1 to 5).
- `ReviewFindingsScenarioTest` — capture and release with the real isolated-cell confidence.
- `CellTacConsistencyTest`, `CellBandwidthConsistencyTest`, `IdentityConsistencyShadowTest` — the
  two signals under test (rows 1 and 2).
- `PendingObservationCaseTest` — the observation forensic case of those signals.

## If you have a laboratory

A test on LTE is what this page lacks most. If you can run one, in an isolated and authorised
setup, open an issue: the app records everything needed to review the result afterwards, and a
negative result is as useful here as a positive one.
