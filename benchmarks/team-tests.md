# Naming more of the room: the team tests

> **Living document.** Last updated 2026-12-20. These tests are on the `hybrid-team` branch of the iPhone app and are not in a store build yet. Back to the [model tests](README.md).

**Summary.** Object Detection's 601-class spotter only knows 601 kinds of things, so we added a "team": the spotter keeps working every frame, and the vision model already on the phone (the describer) names the things it does not know. On photos, today's team named about 0.5 things right per room. Adding an outliner that traces every thing in view (YOLOE-26s, prompt-free) and asking the describer about each outline named about 6.9 right per room, with 3.0 wrong. That outliner is too slow for older phones, so each phone now runs a short self-test and picks a level: QUALITY, FAST or BASIC.

Numbers behind every table are in [`results/`](results/) (see [Data](#data)).

## The team in one paragraph

The 601 spotter draws a box around everything it knows, every frame. Anything it does not cover gets a crop, and the describer (LFM3-Omni-2B, the same model as What's this?) is asked for a short name, one thing at a time. If the answer is unsure, vague or garbled ("white object", "wall"), the app stays silent instead of saying it. At QUALITY, the outliner finds the things; at FAST, only the unknown thing nearest the middle of the screen is asked about; at BASIC, the 601 works alone.

## Test 1: photo replay

We ran the app's own models, rules and geometry on still photos on a Mac and scored every name. The photos are indoor validation photos from Google's Open Images V7, picked by their labels before any model ran. 45 photos were used to pick every setting, and 40 different photos were held back and only used once at the end, as a check.

A name counts as right when it matches an Open Images label on that spot (or a plain synonym, parent or child of it). Most outlined things have no label on that spot, so those names were scored by a separate AI judge that looked at each crop. The describer ran as shipped (IQ2_XS with a Q4_K_M vision part, greedy, 10 tokens, the app's question and answer cleanup).

| On the 45 photos | Right per room | Wrong per room | Describer asks per room |
|---|---|---|---|
| Today's team (601 + Apple saliency + describer) | 0.5 | 0.1 | 0.7 |
| **Outline every thing, then name it** | **6.9** | 3.0 | 10.2 |
| Same, but only the outlined pixels shown (grey around) | 5.9 | 3.4 | 10.2 |
| **Outline every thing, trimmed** | **5.3** | **1.5** | 5.3 |

| On the 40 held-out photos | Right per room | Wrong per room | Describer asks per room |
|---|---|---|---|
| Outline every thing, then name it | 6.0 | 3.9 | 10.2 |
| Outline every thing, trimmed | 3.8 | 2.1 | 4.5 |

The trim uses plain rules, no extra model: a part or near-double outline is merged into the bigger one (on the masks, so a fan on a dresser stays its own thing), an outline the 601 already boxed takes the 601's name, and outlines with a low outliner score (under 0.3) are dropped. Our target was 1 wrong or fewer per room with 5 or more right. No trim reached it. The trim halved the wrong names but cost about a quarter of the right ones on the 45 photos, and held up less well on the held-out 40. The app uses the trimmed version.

Most wrong names come from the outliner tracing a piece (a table edge, a drawer pull, a strip of floor) and the describer guessing a whole object from it. Showing only the outlined pixels made things worse, because the describer loses the context it needs.

## Test 2: the phone picks its own level

The outliner costs about 481 ms per frame on an iPhone 12 Pro Max (about 2 frames a second), so it is used only at QUALITY. The app does not look up the phone's name. On first launch, and after an app or iOS update, it times the 601 on a bundled photo and one describer answer on a bundled crop, and picks a level from that.

| Phone | Describer answer | Self-test total | 601 on the bundled photo | Level picked |
|---|---|---|---|---|
| iPhone 18 Pro Max (iOS 27.2, app 1.4.4 build 54) | 0.25 s warm, 0.26 s cold | 1.99 s | 346 fps | **QUALITY** |
| iPhone 12 Pro Max | 1.63 s | not recorded here | not recorded here | **FAST** |

While the camera runs, the app also steps down a level if the phone gets hot or slow, and back up when it cools, never above the self-test's pick.

## Test 3: a live room walk on the iPhone 18 Pro Max

On 2026-12-20 we walked a room for about 6.5 minutes with the app at QUALITY and the outliner on, and read the app's own log afterwards.

| Measure | Result |
|---|---|
| Describer answers | 15 |
| Names spoken | 13: shelf (3 times), shoes on floor, speaker, wooden wall, scented candle, vase, framed picture, plastic bag, photo frame, black container, blanket |
| Left silent on purpose | 2: "Wall" and "Curved white object" |
| Describer answer time | 0.21 to 0.32 s |
| Outliner time per frame | 110 ms median over 1,042 frames, 415 ms at most |
| Outliner first load | 14.1 s, then a 53 ms warm-up |
| Camera and 601 | about 28 to 30 fps |
| Heat | thermal state 0 (nominal) the whole time; it never stepped down from QUALITY |

These names have not yet been scored against the room by a person. The table shows what the app said and how fast, not how many of the names were right.

**Fairness note.** The photo test and the room walk measure different things (scored photos against an unscored live walk), so their numbers should not be averaged or compared as one score.

## Unit checks

91 tests in 10 suites passed on the iPhone 18 Pro Max at commit 3025c4d: OutlineTrimTests, OutlinerStepDownTests, PhoneLevelChoiceTests, PhoneLevelGovernorTests, FastLevelCenterPickTests, TeamGeometryTests, UnknownTrackerTests, TeamAskPlannerTests, DescriberAnswerTests and TeachingExamplesTests. Before the outliner was added, 75 of 75 passed on the iPhone 12 Pro Max at commit 74b87b3.

## Limitations

45 plus 40 photos is a small set, so per-room numbers are rough (about plus or minus 0.3). The held-out photos needed fewer everyday objects to qualify, so those rooms are simpler.

The photo test ran on a Mac, with the outliner in PyTorch rather than the phone's Core ML version, so its boxes could differ a little on a phone. Only the phone tables give phone speeds.

The room walk is one room, one phone and one walk, and its names are not scored yet.

## What comes next

The outliner model is about 24 MB. Next, it will be downloaded only on phones that pick QUALITY, instead of being built into the app, so the App Store download does not grow. Then a person will score a room walk against what is really in the room.

## Credits

**Ultralytics** for YOLOE-26s prompt-free, the outliner, used under AGPL-3.0. **THU-MIG** for the original YOLOE work. **Liquid AI** for LFM3-Omni-2B, the describer, used under the LFM Open License v1.0. **Google** for Open Images V7 (labels CC BY 4.0); the photos themselves are not published here. **Apple** for the objectness saliency built into iOS.

## Data

| File | What it holds |
|---|---|
| [team-photo-replay.csv](results/team-photo-replay.csv) | Per-room right, wrong and unsure names for every photo replay variant, on the 45 and the held-out 40 |
| [team-phone-levels.csv](results/team-phone-levels.csv) | Self-test numbers and the level each phone picked |
| [team-room-walk-2026-12-20.json](results/team-room-walk-2026-12-20.json) | Totals from the iPhone 18 Pro Max room walk (not scored against the room) |

## Changelog

- **2026-12-20.** First published: photo replay, outline test and trim, phone self-test and levels, the iPhone 18 Pro Max room walk, and unit checks at 3025c4d.
