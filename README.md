<div align="center">

# ✨ RealTime AI Camera ✨

### 👁️ A camera that tells you what it sees — out loud, offline, on your phone.

Point it at something and it names it. Hold it up to a bill and it reads the bill.
Press one button and it describes the whole room in a sentence you can act on.
**No account. No signal. No server. Nothing ever leaves the phone.**

It is a native iPhone and Android app that runs object detection, text recognition and a
a vision-language model on the phone itself, and speaks what they find out loud.

### [![Download on the App Store](https://img.shields.io/badge/Download_on_the-App_Store-0D96F6?style=for-the-badge&logo=apple&logoColor=white)](https://apps.apple.com/us/app/id6751230739) [![Get it on Google Play](https://img.shields.io/badge/Get_it_on-Google_Play-01875f?style=for-the-badge&logo=googleplay&logoColor=white)](https://play.google.com/store/apps/details?id=com.mattmacosko.realtimeaicam) [![Downloads, both stores](https://img.shields.io/endpoint?url=https%3A%2F%2Fnicedreamzwholesale.com%2Fsoftware%2Fbadge-realtime-ai-cam.json&style=for-the-badge&logo=appstore&logoColor=white&labelColor=1a7f37)](https://nicedreamzwholesale.com/software/#apps)


**Free on [iPhone](https://apps.apple.com/us/app/id6751230739) and [Android](https://play.google.com/store/apps/details?id=com.mattmacosko.realtimeaicam) — no ads, no subscription, nothing to buy inside.**

<!-- live-stats:start -->

⭐ **3,991** stars across all my GitHub repos ([github.com/nicedreamzapp](https://github.com/nicedreamzapp)) · ⬇️ **139,039** downloads across all my Hugging Face models ([huggingface.co/divinetribe](https://huggingface.co/divinetribe))<br>
This repo: ⭐ **15** stars · models on Hugging Face: [Vision-Narrator-0.8B-4bit-mlx](https://huggingface.co/divinetribe/Vision-Narrator-0.8B-4bit-mlx) · [yolov8n-oiv7-coreml](https://huggingface.co/divinetribe/yolov8n-oiv7-coreml) (⬇️ **1,642** of those downloads)

<!-- live-stats:end -->

**[How we pick the AI model (living benchmark) →](benchmarks/)**

**[Next: Live Room Mode, the plan for real-time room narration →](roadmap/live-room-mode.md)**

</div>

### 🆕 New in iPhone 1.4.5 and Android 1.31: Object Detection names more than 601 things

<a href="https://youtu.be/M5WYxwHjRb0"><img src="https://img.youtube.com/vi/M5WYxwHjRb0/maxresdefault.jpg" width="620" alt="Watch the 1.4.5 team update video on YouTube"></a>

**[▶ Watch the 2-minute video on YouTube](https://youtu.be/M5WYxwHjRb0)**: how the three helpers work as a team to name things the app never knew before.

Object Detection used to know exactly 601 kinds of things. Anything else in the room was invisible, and so was anything the detector happened to miss. Now three helpers work as a team, all on the phone:

- **The spotter** (YOLOv8n trained on Google's Open Images) still boxes the 601 things it knows, every frame.
- **The outliner** (YOLOE-26s, prompt-free) traces the outline of everything else in view, even things it has no name for.
- **The describer** (LFM3-Omni-2B, the same model behind What's this?) looks at each outlined thing, closest to the middle of the screen first, and gives it a short name. That name is drawn and spoken like any 601 object.

**It stays quiet when it isn't sure.** Vague or garbled names like "white object" or "wall" are never spoken. A wrong name is worse than no name.

**Names stay with the right thing.** Each name is tied to what the thing looks like (Apple Vision feature prints on iPhone, a small on-device image embedder on Android), not to where it sat on the screen. Turning the phone about 17 degrees makes every name prove itself again, and an answer that arrives after the view changed is thrown away. This came straight from real use: in an early build a lamp got called the bed after the phone swung over, and that can't happen now.

**Fast on fast phones, smooth on older ones.** The app never looks up what phone you have. It times itself the first time Object Detection runs and picks a level:

| Level | What it does | Example |
|---|---|---|
| **Quality** | The full team. A new thing in the middle gets a name in about half a second. | iPhone 18 Pro Max |
| **Fast** | Names the unknown thing nearest the middle of the screen. | iPhone 12 Pro Max |
| **Basic** | The 601 spotter alone, as before. | Older or busy phones |

If the phone gets hot or drops below 20 frames a second, it steps down a level, and steps back up when it cools. Only Quality phones download the outliner (about 24 MB on iPhone, 49 MB on Android), once, automatically, on Wi-Fi only, from our own server, so the app stays the same size for everyone else.

**The numbers.** On 45 indoor test photos, the old way named about 0.5 things right per room. The team names about 5 right per room, with about 1.5 wrong (3.8 right and 2.1 wrong on 40 held-out photos, so there's room to grow). Every test, file and caveat is on the [team tests page](benchmarks/team-tests.md).

I built RealTime AI Cam to dive into learning object detection and AI. It's my passion, and if I can help people along the way while I'm building it, that is my goal. That's why it's free and open source.

### 🧭 Where RealTime AI Cam is going

This is a no-holds-barred app for blind and low-vision people, and it keeps getting better with every update. When a better on-device model shows up, we test it on real photos, publish the results in the [living benchmark](benchmarks/), and ship the winner.

**The smartest model your phone can run fast (live in iPhone 1.4.3 and Android 1.29).** On first launch the app runs a short speed check and picks the most accurate of four levels it can run in time: **Sharp** for the newest phones, **Clear** for recent ones, **Balanced** for most phones, and **Quick** for older and budget phones. Every phone works, and newer phones get more detail. You can switch levels any time in settings.

**Accuracy first when it matters.** Medicine, money, mail and labels always get the most careful model your phone can run, even if it takes a little longer. Looking around a room stays quick.

**Live Room Mode (in the works).** Hold the phone up and it describes the room, remembers what it already told you, and only speaks up when something new shows up or something needs your attention. [Read the plan](roadmap/live-room-mode.md).

**Beyond 601 objects.** Since 1.4.5 / 1.31 the live view names things outside its 601 list (see above). Next: score live room walks against what's really in the room, and keep pushing toward thousands of things, all still on the phone.

<div align="center">

<br>

![Works Offline](https://img.shields.io/badge/Works_Offline-100%25-brightgreen?style=for-the-badge)
![Privacy First](https://img.shields.io/badge/Privacy-First-red?style=for-the-badge&logo=shield)
![VoiceOver](https://img.shields.io/badge/VoiceOver_%26_TalkBack-Built_In-8A2BE2?style=for-the-badge&logo=apple)
![YOLOv8 Classes](https://img.shields.io/badge/YOLOv8-601_Classes-yellow?style=for-the-badge)
![LiDAR](https://img.shields.io/badge/LiDAR-Supported-cyan?style=for-the-badge)
![On Device AI](https://img.shields.io/badge/AI-100%25_On_Device-purple?style=for-the-badge)
![License](https://img.shields.io/badge/License-AGPL--3.0-blue?style=for-the-badge)

</div>

<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s01-banner-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s01-banner-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s01-banner.svg" width="100%" alt="01. See it work. A 90-second demo and screenshots"></picture>
<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/40623c1e6c905cdef3614a50cf3c24b049bec1de/assets/readme/s01-r1-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/40623c1e6c905cdef3614a50cf3c24b049bec1de/assets/readme/s01-r1-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/40623c1e6c905cdef3614a50cf3c24b049bec1de/assets/readme/s01-r1.svg" width="100%" alt="601 object classes, YOLOv8 on Open Images V7. 7 parts shown below, all real screen recordings. Large download, because the narrator model is inside; the size depends on the level your phone uses."></picture>

### 📷 Each part in pictures

<div align="center">

<table>
<tr><td width="50%" align="center"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/main/assets/readme/parts/live-detection.jpg" width="100%" alt="Live Detection at a concert"><br><sub><b>Live Detection</b> calls out what's around you as you move: people, a guitar, a drum.</sub></td><td width="50%" align="center"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/main/assets/readme/parts/whats-this.jpg" width="100%" alt="What's this? describing a gravel lot"><br><sub><b>What's this?</b> Point, press, and hear what's in front of you.</sub></td></tr>
<tr><td width="50%" align="center"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/main/assets/readme/parts/at-a-show.jpg" width="100%" alt="Describing a dark stage"><br><sub><b>At a show</b> it tells you who's on stage and where they are.</sub></td><td width="50%" align="center"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/main/assets/readme/parts/just-ask.jpg" width="100%" alt="Asking out loud if there is a dog"><br><sub><b>Just ask.</b> Hold the button and ask it anything about the picture.</sub></td></tr>
<tr><td width="50%" align="center"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/main/assets/readme/parts/your-photos.jpg" width="100%" alt="Describing a photo from the library"><br><sub><b>Your photos too.</b> Pick any picture you already have and hear what's in it.</sub></td><td width="50%" align="center"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/main/assets/readme/parts/picture-or-page.jpg" width="100%" alt="Reading a postal notice"><br><sub><b>Picture or Page</b> lines up a letter, reads it, and tells you what it means.</sub></td></tr>
<tr><td width="50%" align="center"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/main/assets/readme/parts/help-me-aim.jpg" width="100%" alt="Help Me Aim taking a photo of a dog"><br><sub><b>Help Me Aim.</b> Say what you want and it talks you into the shot, then tells you what it got.</sub></td><td width="50%" align="center"><b>All offline.</b><br><sub>Every picture here is a real screen recording. No account, no ads, nothing leaves your phone. The newest video is at the top of this page.</sub></td></tr>
</table>

🎙️ **On the podcast:** [Blind Android Users, Episode 307: Meet the Developer of RealTime AI Cam](https://youtu.be/VJ0atAEWl1g?t=871)

</div>

### 📸 Screenshots

<div align="center">

| 🌎 **Translation** | 🐶 **Detection** | 🏠 **Home Screen** | 📱 **App Info** | 📏 **LiDAR Distance** |
| --- | --- | --- | --- | --- |
| <img src="./ios/IMG_2169.png" width="140" style="border-radius: 10px;"> | <img src="./ios/IMG_2208.png" width="140" style="border-radius: 10px;"> | <img src="./ios/HomeSCreen1.png" width="140" style="border-radius: 10px;"> | <img src="./ios/IMG_2224.jpeg" width="140" style="border-radius: 10px;"> | <img src="./ios/IMG_2247.png" width="140" style="border-radius: 10px;"> |
| *Offline translation* | *601 object classes* | *Clean, native UI* | *Everything on the phone* | *Pro model depth sensing* |

</div>

<img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s01-rule.svg" width="100%" alt="">

<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s02-banner-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s02-banner-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s02-banner.svg" width="100%" alt="02. What I built, and where it started. From a robot in a chicken coop to a phone"></picture>
<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s02-r1-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s02-r1-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s02-r1.svg" width="100%" alt="The iOS app. SwiftUI screens and the camera pipeline with thermal throttling. Vision Narrator 0.8B. The on-device narrator, run through upstream MLX Swift. The Android port. Jetpack Compose UI and a TensorFlow Lite detector."></picture>

### 🛠️ What I built

Designed, written and shipped by **Matt Macosko** (NiceDreamzApps). The detector, the base
language model and the inference runtimes are upstream work, credited below; the app around
them is this repo.

- 📱 **The iOS app**: SwiftUI screens ([`ContentView.swift`](ios/project%20601/ContentView.swift), [`HomeView.swift`](ios/HomeView.swift)) and the camera pipeline with thermal throttling ([`CameraViewModel.swift`](ios/CameraViewModel.swift))
- 🎯 **Detection around upstream YOLOv8**: 601-class decoding and the indoor/outdoor filters ([`YOLOv8Processor.swift`](ios/YOLOv8Processor.swift)), tracking ([`ObjectTracker.swift`](ios/ObjectTracker.swift)), LiDAR distance ([`LiDARManager.swift`](ios/LiDARManager.swift))
- 🗣️ **The on-device narrator**: LFM3-Omni-2B by Liquid AI through upstream llama.cpp ([`LlamaVisionEngine.swift`](ios/project%20601/LlamaVisionEngine.swift), [`OnDeviceVisionNarrator.swift`](ios/project%20601/OnDeviceVisionNarrator.swift)), a check that says what is wrong with a bad shot before the model runs ([`FrameQualityGate.swift`](ios/project%20601/FrameQualityGate.swift)), and model lookup with a size- and hash-checked install ([`VisionModelStore.swift`](ios/project%20601/VisionModelStore.swift), [`make_manifest.py`](tools/make_manifest.py)). The model is used untrained under the LFM Open License v1.0, converted and quantized by Nice Dreamz; see [CREDITS.md](CREDITS.md) and [NOTICE.md](NOTICE.md)
- 📖 **Reading**: live OCR on Apple Vision ([`LiveOCRViewModel.swift`](ios/LiveOCRViewModel.swift)), careful single-page reads ([`PageScanner.swift`](ios/project%20601/PageScanner.swift)), mail and bill summaries in plain code with no model ([`MailSummarizer.swift`](ios/project%20601/MailSummarizer.swift)), a second check on dollar amounts ([`MoneyCrossCheck.swift`](ios/project%20601/MoneyCrossCheck.swift)), translation into English through Apple's offline language packs, with Spanish idioms checked first and our dictionary ([`SpanishTranslationEngine.swift`](ios/SpanishTranslationEngine.swift)) only as the fallback
- 📸 **Help Me Aim**: talks a blind photographer into the shot, then takes it, finding what you name with the open-vocabulary YOLOE detector ([`HelpMeAim.swift`](ios/project%20601/HelpMeAim.swift)), with unit tests in [`project 601Tests/`](ios/project%20601Tests/)
- 🤖 **The Android port**: Jetpack Compose UI ([`ui/`](android/app/src/main/java/com/mattmacosko/realtimeaicam/ui/)), the TensorFlow Lite detector ([`YoloDetector.kt`](android/app/src/main/java/com/mattmacosko/realtimeaicam/detection/YoloDetector.kt)), a JNI bridge to upstream llama.cpp that probes the GPU before trusting it ([`narrator_jni.cpp`](android/app/src/main/cpp/narrator_jni.cpp), [`NarratorEngine.kt`](android/app/src/main/java/com/mattmacosko/realtimeaicam/narrator/NarratorEngine.kt)), Google ML Kit for on-device reading and translation, and the model conversion tooling ([`android/tools/`](android/tools/))

### 🐔 Where it started

This began as the eyes of a **robot that watched a chicken coop**.

The robot had to know what it was looking at while standing in a coop, where there is no wifi
worth trusting and no reason to believe a server will answer. So the recognition had to run on
the machine itself. That one constraint never went away, and it is why every part of this app
still runs on your device and not on somebody else's computer.

The camera turned out to be more useful than the robot. It moved to a phone. Then blind and
low-vision users found it, and told us what it was really for.

> **Chicken is still class 109 of the 601.** So are Fox, Raccoon, Owl and Eagle.

**The model:** [LiquidAI/LFM3-Omni-2B](https://huggingface.co/LiquidAI/LFM3-Omni-2B) (Liquid AI, LFM Open License v1.0). Up to iOS 1.3.5 and Android 1.22 the app ran **Vision Narrator 0.8B** ([divinetribe/Vision-Narrator-0.8B-4bit-mlx](https://huggingface.co/divinetribe/Vision-Narrator-0.8B-4bit-mlx))

<img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s02-rule.svg" width="100%" alt="">

<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s03-banner-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s03-banner-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s03-banner.svg" width="100%" alt="03. What it does for you. Talks back, built for VoiceOver and TalkBack"></picture>
<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s03-r1-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s03-r1-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s03-r1.svg" width="100%" alt="Press What&#x27;s this? The phone speaks one to three plain sentences about what the camera sees. Hands off the shutter. A spoken countdown, then it takes the picture for you. It never refuses a shot. Dark or blurry, it says so and describes what it can."></picture>

### 🗣️ The part that matters most

<div align="center">

### **Press *What's this?* and the phone talks back.**

</div>

It speaks one to three plain sentences about what the camera is actually looking at —
where you are, what's near you and on which side, people, anything moving, hazards.
Point it at mail and it leads with **what the page is and who sent it**, then the number
that matters, then the deadline, then what happens if it's ignored.

This runs on a **small vision-language model that ships inside the app**: since iOS 1.3.6 and
Android 1.23 that is [LFM3-Omni-2B](https://huggingface.co/LiquidAI/LFM3-Omni-2B) from Liquid AI, run by llama.cpp, instead of calling somebody's server. That's most of why the download is
large, and it's the whole point. It works in airplane mode, on a plane, in a basement, in a
country where your data plan doesn't.

> **It never refuses a shot.** Dark, blurry, cut off — it says so in a few words and then
> describes whatever it can make out anyway. It will not hand the picture back and tell you
> to take another one.

### ♿ Built for VoiceOver and TalkBack

This app is used every day by blind and low-vision people. The accessibility work isn't a
checkbox at the end, it *is* the product.

<table>
<tr>
<td width="50%">

### 🔔 **Hands off the shutter**
A spoken countdown before the photo. Tap once, it counts **three, two, one** out loud with
a tap you can feel each second, then fires — so your hand is off the phone at the moment it
takes the picture. Pressing the button was what blurred the shot.

### 🎙️ **Your voice, or its voice**
A switch hands every spoken line to VoiceOver or TalkBack instead, so you hear it in your
voice at your speed and nothing talks over anything.

</td>
<td width="50%">

### 🗂️ **Every voice your phone has**
Not a short list of favourites. Voices you install or enable yourself show up, and the list
scrolls.

### 🔦 **One-tap flashlight**
Full brightness on the first tap. No brightness menu to get through first.

### 🖼️ **Describe photos you already have**
Straight from your library, not just what the camera is pointed at.

</td>
</tr>
</table>

Every control is labelled, and the labels say **what the thing does**, not what it's called.

Feature requests from the [AppleVis](https://www.applevis.com/) community are credited by name
in the commit history and in the source comments. If something is unlabelled, read in the wrong
order, or just not useful — say so, and it gets fixed.

### ✨ Everything it does

<table>
<tr>
<td width="50%">

### 🎯 **Sees**
- 🗣️ **Scene & page description** — LFM3-Omni-2B by Liquid AI, on the phone
- 🐶 **Object detection** — YOLOv8, **601 classes** from Open Images V7
- 🏠 **Indoor / outdoor modes** — swaps the whole list of things the detector may name, so your bathroom stops containing a skyscraper
- 📏 **LiDAR distance** — per-object depth on Pro models
- 📸 **Help Me Aim**: says where to move the phone until the subject is in frame, then takes the picture

</td>
<td width="50%">

### 📖 **Reads**
- 📝 **Live English OCR** — printed text, out loud, no shutter press
- ✉️ **Mail & bill mode** — what it is, who sent it, the amount, the deadline
- 🌎 **Translation into English** — printed Spanish offline out of the box, 16 more languages after a one-time download (iPhone)
- 🔊 **Speaks it all aloud** — in its voice or in yours

</td>
</tr>
</table>

<img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s03-rule.svg" width="100%" alt="">

<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s04-banner-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s04-banner-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s04-banner.svg" width="100%" alt="04. How it works, and privacy. Everything stays on the phone"></picture>
<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s04-r1-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s04-r1-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s04-r1.svg" width="100%" alt="No data collection. Zero telemetry or analytics. Airplane mode works. No internet required. No account. Install and use it."></picture>

### ⚡ How it's put together

```mermaid
graph TB
    A[📱 Camera Frame] --> B[🎯 YOLOv8 · 601 classes]
    A --> C[📝 Vision OCR]
    A --> D[🗣️ On-device Vision-Language Model]
    A --> H[📏 ARKit LiDAR Depth]

    B --> E[⚡ Metal]
    C --> G[🌎 Offline Translation]
    E --> F[🧠 Neural Engine]
    D --> F
    F --> I[🔊 Spoken Output · VoiceOver or in-app voice]
    H --> I

    D --> J[🔒 100% On-Device · nothing leaves the phone]
    B --> J
```

| Component | Technology | Purpose |
|---|---|---|
| 🗣️ **Narrator** | Four levels, each phone picks the most accurate one it can run in time (iPhone 1.4.3, Android 1.29) · llama.cpp. Score out of 96: **Sharp** LFM3-Omni-2B 8-bit, 2.0 GB, 78.5 · **Clear** LFM3-Omni-2B 3-bit, 1.1 GB, 75.5 · **Balanced** LFM3-Omni-2B 2-bit, 735 MB, 57.5 · **Quick** Vision Narrator 0.8B (my own model), 625 MB, 49 | Scene and page description |
| 🤖 **Detector** | YOLOv8 (Ultralytics) · YOLOE for Help Me Aim | 601-class object detection, finding a named object |
| 📖 **Reading** | Apple Vision + Apple Translation (iOS) · Google ML Kit (Android), all on device | Reading text out loud, translating it |
| 🏗️ **UI** | SwiftUI (iOS) · Jetpack Compose (Android) | Native interface on both |
| ⚡ **Acceleration** | CoreML + Metal + Neural Engine · TensorFlow Lite | Hardware-optimized inference |
| 📊 **Dataset** | Open Images V7 | The 601 classes |
| 📏 **Depth** | ARKit LiDAR | Per-object distance |
| 🔋 **Optimization** | Thermal & battery aware, adaptive frame rate | Runs all day |

### 🔒 Privacy guarantee

<div align="center">

### 🛡️ **Your data never leaves your device**

| Privacy Feature | Status | Description |
|---|---|---|
| 📊 **Data Collection** | ❌ **NONE** | Zero telemetry or analytics |
| 🌐 **Internet Required** | ❌ **NO** | Works in airplane mode |
| 📍 **Location Tracking** | ❌ **NEVER** | No GPS or location access |
| 🏢 **Cloud Processing** | ❌ **NONE** | 100% on-device AI, model included |
| 👤 **Account Required** | ❌ **NONE** | Install and use it |

**🔐 Privacy is non-negotiable. Everything happens locally.**

</div>

> The one network call in the code: if a build does not have the narrator model inside it,
> the iPhone app offers a **Download** button and fetches it once, only when tapped
> ([`VisionModelStore.swift`](ios/project%20601/VisionModelStore.swift)). App Store and
> Google Play builds ship with the model, so they never make it.

<img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s04-rule.svg" width="100%" alt="">

<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s05-banner-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s05-banner-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s05-banner.svg" width="100%" alt="05. Both platforms, and getting started. iOS, Android, build from source"></picture>
<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s05-r1-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s05-r1-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s05-r1.svg" width="100%" alt="iOS 17+. Live on the App Store, free. Android 8+. Live on Google Play, free. What&#x27;s this? needs Android 9+ on arm64. Xcode 16+. For building from source on macOS."></picture>

### 📦 Both platforms, one repo

### 📱 iOS — [`ios/`](ios/)

SwiftUI, CoreML, Metal and the Neural Engine. Full source, the Xcode project, and the YOLOv8
CoreML model.

**Status:** ✅ [Live on the App Store](https://apps.apple.com/us/app/id6751230739), free.

### 🤖 Android — [`android/`](android/)

The Android port: TensorFlow Lite YOLOv8 across the same 601 classes, with the model and the
conversion tooling included.

**Status:** ✅ [Live on Google Play](https://play.google.com/store/apps/details?id=com.mattmacosko.realtimeaicam), free.

### 🚀 Getting started

### 📋 **Requirements**
- **Device:** iPhone with **iOS 17+** — the download is large because the narrator model is inside the app; the size depends on the level your phone uses
- **Android:** Android 8+ for detection and reading; *What's this?* needs Android 9+ on a 64-bit (arm64) phone
- **Optional:** a LiDAR-equipped iPhone for distance measurement
- **Development:** macOS with Xcode 16+ (the MLX Swift and swift-transformers packages resolve on first open), or Android Studio for `android/`

### ⚙️ **Quick setup**
```bash
# 1. Clone the repository
git clone https://github.com/nicedreamzapp/RealTimeAICam.git

# 2. Navigate to the iOS project
cd RealTimeAICam/ios

# 3. Open in Xcode
open "RealTime Ai Cam.xcodeproj"

# 4. Connect your iPhone and build!
```

In Xcode, pick your own signing team (and a bundle identifier of your own) under Signing & Capabilities before you run on a device.

The narrator weights are too large for git and are not in this repo. A build from source
works for detection, reading and translation straight away; *What's this?* shows a
**Download** button on the home screen and fetches the model (about 622 MB) the first time.

**Android:** the arm64 build links against prebuilt llama.cpp libraries and loads model files
that are also not in git, so build those first by following [`android/NARRATOR.md`](android/NARRATOR.md),
then open `android/` in Android Studio.

### 🚧 **Known limits**
- *What's this?* on Android works but is slow on budget phones: about 87 s on a Helio P35, the only phone timed so far ([`NARRATOR.md`](android/NARRATOR.md))
- No *What's this?* on 32-bit Android phones; detection and reading still work there
- LiDAR distance is iPhone Pro only

### 🔑 **Required permissions**
- 📷 **Camera** — required, it's a camera
- 🖼️ **Add to photo library**: optional, so Help Me Aim can save the pictures it takes (picking a photo to describe needs no permission)
- 🎙️ **Microphone + speech recognition**: optional, only while you hold the button to ask a question about a photo, transcribed on the phone

### 🔧 Advanced customization

<details>
<summary>🤖 <strong>Swap the YOLOv8 model</strong> (click to expand)</summary>

<br>

1. **Replace the model file**
   ```
   ios/yolov8n_oiv7.mlpackage  →  YourCustomModel.mlpackage
   ```

2. **Update the processor**
   - Modify `YOLOv8Processor.swift` if input/output shapes differ (it loads the generated `yolov8n_oiv7` class and expects 601 classes)
   - Adjust the class labels in `ios/class_names.txt`
   - If you change the class list, update the indoor/outdoor sets in `YOLOv8Processor.swift` too, or the filters will drop classes that no longer exist

3. **Large models**
   - Use **Git LFS** for models over 100 MB
   - Consider quantization for better performance

### ⚡ **Performance tuning**
- Adjust inference frequency in the camera pipeline
- Modify confidence thresholds for different use cases
- Enable or disable features based on device capability

</details>

<img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s05-rule.svg" width="100%" alt="">

<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s06-banner-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s06-banner-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s06-banner.svg" width="100%" alt="06. Contributing, support and license. Credits and how to reach me"></picture>
<picture><source media="(max-width: 610px), (min-width: 768px) and (max-width: 895px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s06-r1-m.svg"><source media="(max-width: 1149px)" srcset="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s06-r1-mid.svg"><img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s06-r1.svg" width="100%" alt="AGPL-3.0. The same license as the YOLOv8 detector it is built on. Accessibility testing. With a real screen reader: the most valuable thing anyone can send. Support. info@nicedreamzwholesale.com."></picture>

### 🤝 Contributing

<div align="center">

### 🌟 **Contributions welcome** 🌟

</div>

**📝 Before submitting a PR, please include:**
- 📱 Device model + OS version tested
- 🔄 Steps to reproduce any issue
- 📋 Crash logs or error messages, if any
- 📸 Screenshots or a short video
- 🧪 Results on more than one device if you can

**🎯 Areas where help is especially welcome:**
- ♿ **Accessibility testing with a real screen reader** — the most valuable thing anyone can send
- 🌍 Additional languages for translation and for the interface
- 🎨 UI and UX improvements
- ⚡ Performance optimization
- 🐛 Bug fixes and stability

### 📞 Support & contact

<div align="center">

### 💬 **Need help?**

[![Email Support](https://img.shields.io/badge/Email-info@nicedreamzwholesale.com-red?style=for-the-badge&logo=gmail)](mailto:info@nicedreamzwholesale.com)
[![Website](https://img.shields.io/badge/Product_Page-nicedreamzwholesale.com-blue?style=for-the-badge&logo=safari)](https://nicedreamzwholesale.com/github-realtime-ai-camera/)

</div>

- Product page: https://nicedreamzwholesale.com/github-realtime-ai-camera/
- Questions or bugs: **info@nicedreamzwholesale.com**

The narrator here runs on llama.cpp on the phone. On the Mac I use MLX for [claude-code-local](https://github.com/nicedreamzapp/claude-code-local), which runs Claude Code with local models and no API key.

### 📄 License & credits

### ⚖️ **License**

The code is licensed under **AGPL-3.0**, the same license as the YOLOv8 detector it is built on. You can use, study, change and share it, as long as you share your changes under the same terms. The "RealTime AI Cam" name and app icon are not licensed, so a build you publish needs its own name and icon.

See [LICENSE](LICENSE) for the full text and [NOTICE.md](NOTICE.md) for the name, icon and third-party notices.

### 🙏 **Acknowledgments**

| Component | Creator | License |
|---|---|---|
| 🤖 **YOLOv8** | © Ultralytics | AGPL-3.0 |
| 📊 **Open Images V7** | © Google | CC BY 4.0 |
| 🍎 **CoreML, Metal, SwiftUI, ARKit** | © Apple Inc. | Apple Developer Agreement |
| 🤖 **TensorFlow Lite, Jetpack Compose** | © Google | Apache 2.0 |
| ♿ **Feature requests & testing** | The [AppleVis](https://www.applevis.com/) community | with thanks |
| 🎨 **App design & development** | © NiceDreamzApps | AGPL-3.0 |

<img src="https://raw.githubusercontent.com/nicedreamzapp/RealTimeAICam/b15505da3532f26d1b783de23d4d2ab89580c94c/assets/readme/s06-rule.svg" width="100%" alt="">

<div align="center">

### Get the app

[![Download on App Store](https://img.shields.io/badge/Download-App%20Store-007AFF?style=for-the-badge&logo=apple&logoColor=white)](https://apps.apple.com/us/app/id6751230739)
[![Get it on Google Play](https://img.shields.io/badge/Get_it_on-Google_Play-01875f?style=for-the-badge&logo=googleplay&logoColor=white)](https://play.google.com/store/apps/details?id=com.mattmacosko.realtimeaicam)
[![GitHub Stars](https://img.shields.io/github/stars/nicedreamzapp/RealTimeAICam?style=for-the-badge&logo=github)](https://github.com/nicedreamzapp/RealTimeAICam)
[![GitHub Forks](https://img.shields.io/github/forks/nicedreamzapp/RealTimeAICam?style=for-the-badge&logo=github)](https://github.com/nicedreamzapp/RealTimeAICam/fork)

### 🚀 **Made with ❤️ by NiceDreamzApps**

</div>

---

<div align="center">
<sub>© 2026 RealTime AI Camera • Open Source • Privacy-First • Built to be heard</sub>
</div>

<!-- ND-MORE:START -->

---

### More from Nice Dreamz LLC

This project is one of many open source tools, apps and hardware builds from Nice Dreamz LLC.

**[See every project and app →](https://nicedreamzwholesale.com/software/)** · [This project's page](https://nicedreamzwholesale.com/software/realtimeaicam/) · [Local AI models](https://nicedreamzwholesale.com/software/local-ai-models/) · [Work with me](https://nicedreamzwholesale.com/software/work-with-me/) · [claude-code-local](https://github.com/nicedreamzapp/claude-code-local)

<!-- ND-MORE:END -->
