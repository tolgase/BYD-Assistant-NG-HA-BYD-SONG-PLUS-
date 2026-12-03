# BYD Assistant NG — Song PLUS edition

A modified build of BYD Assistant NG (GPL-3.0, see LICENSE and NOTICE.md) for the BYD Song PLUS DM-i 2025 (DiLink 5.0).

## Changes from upstream
- Car writes go through the car's `autoservice` binder first (setInt, transaction 6), then the SDK's `set()`.
  On DiLink 5.0 the SDK refuses writes from the ADB shell identity, which is why commands answered "failed".
- State read-back falls back to `autoservice` getInt (transaction 5) when the SDK answers "unsupported".
- Climate uses the A/C feature table (AC_*_SET ids, device 1000) first, then the original byd_airconditioning route.
  Fixed: air source, ventilation, compressor, auto, front/rear defrost pointed at state ids instead of SET ids.
- Ambient colour / brightness use SET_INTERIOR_ATMOSPHERE_LAMP_COLOR_SET / _BRIGHTNESS_SET (the Song has no
  setIALColor route): colour is the car's own palette number (1-31), brightness its raw level.
- Removed controls this car does not have (feature reads 65535 or missing): fridge, rear seat heating/ventilation,
  mirror tilt in reverse, headrest sound.
- Feature ids under 2,000,000 are treated as firmware placeholders and never written.
- Own application id `com.bydassistantng.songplus` (installs next to the upstream app), name "BYD Assistant NG (Song PLUS)".

## Build
`./build-voice.sh` (needs Docker). Output: `out/byd-assistant-songplus.apk`. Keep `signing/`.

## 1.2.2
- An accepted write counts as done; the car's status is reported as a note, not as a failure (the Song's states lag
  or use another scale, so a strict check said "failed" for commands that worked).
- Ambient colour by name (pink, purple, blue, cyan, green, yellow, orange, red, warm/cold white...): palette number
  = the Leopard's setIALColor code / 4.

## 1.3.0
- Offline instant car commands (package `quick`): Vosk speech recognition on the head unit (models from
  alphacephei.com/vosk/models, Apache-2.0, downloaded once in Settings → Car: Tunisian Derja 158 MB, French 41 MB,
  English 40 MB) + a phrase parser for English, French and Tunisian Arabic. Without internet the wheel button runs
  one offline command and shows the result on the banner; with internet the first phrase of a conversation is done
  at once and Gemini is told it is already done.
- Scenes (`run_scene`): cool down, warm up, defrost, close everything, air out, climate off.
- `read_car what=status`: windows, doors, sunroof, A/C, seats, battery and ranges in one reading.
- French as an assistant language; Tunisian (Derja) as an Arabic dialect; the prompt knows Tunisian car words.
- Release build without code shrinking (Vosk uses JNA).

## 1.4.0: names
- A new **Names** step in setup, right after the language: the assistant's name, the car's name and your name. All are optional.
- Already set up? Home asks once after the update ("Later" skips it). Change them any time in **Settings → Assistant → Names**.
- The names go into the assistant's instructions: it introduces itself by its name, knows that the car's name means this car, and greets you by name now and then. Names are cleaned (24 characters, no quotes or brackets), so they can't change the instructions.
- The assistant is still started with the steering-wheel button or a tap. It doesn't listen for its name all the time.

## 1.5.0: rebuilt on upstream's DiLink 5.0 work
Upstream solved DiLink 5.0 the same way this edition did, more thoroughly and with tests, so this edition is now
rebased onto it instead of carrying its own version of the same thing.

- **Dropped from here, taken from upstream:** the hand-written `autoservice` route and the climate fallback. Upstream's
  native route, A/C route, permission-refusal reporting and platform detection replace them.
- **Controls are found by name.** Upstream reads the car's own feature table and uses this car's number for each
  control, offering only what the car actually has. The hand-built Song PLUS number list is no longer what drives it.
- **Climate is named too (new here).** Upstream reached the climate through the A/C binder property without a name, and
  its numbers are not a Song PLUS's. Every climate control now carries the car's name for it, a name resolves whichever
  group the firmware files it under, and climate is never withheld when a car does not use the name — it falls back to
  the verified number. Covered by `ClimateNameResolutionTest`.
- **Kept from this edition:** the offline Vosk commands (Tunisian Derja, French, English), the scenes, `read_car`, and
  the names given to the assistant, the car and the driver.
- **Kept from upstream:** Indonesian, the shared-log redaction, and the release-notes tooling.

## 1.6.1: update from your own server
- **Updates from your own server**, not GitHub. Build with
  `-Passistant.updateUrl=https://<your server>/<path>/api/app/voice/releases` and, where the server asks for one,
  `-Passistant.updateToken=<token>`. Left empty, the app behaves exactly as upstream and checks GitHub.
  Downloads stay held to that server's own host, as a GitHub source is held to github.com, so a release list
  cannot send the app to fetch an APK from somewhere else. The token is sent to that host alone.
- **Controls the car names but does not have are withheld.** The fridge, the rear seat heating and the mirror that
  tilts in reverse all read "not fitted" on a Song PLUS; they are no longer offered.
- **A control can be added by name alone**, with no feature number written down.
- **Fixed:** `ac.compressor` named a feature this car does not have (`AC_COMPRESSOR_STATE`); it is `AC_COMPRESSOR_MODE`.
- **Fixed a build break from the rebase:** taking upstream's `ReflectionVehicleController` whole dropped this
  edition's `CAR_STATUS` branch, so `read_car` had nowhere to go and the app would not compile. Restored.

## 1.7.0: Neon look
- **Neon style** (default), matching the remote dashboard: near-black blue page, dark glass cards with a faint accent
  edge, one glowing accent colour. **Classic** (the original calm look) stays one tap away.
- **Voice orb** on Home instead of the round button: breathes when idle, rings spread while listening, an arc runs
  round it while thinking or acting on the car, it pulses while speaking, red when something failed.
- **Settings → App → Appearance:** style (Neon / Classic), accent colour (cyan, purple, green, amber), animations
  on/off (off: the orb stays still), larger text (everything one step bigger for reading from the driver's seat).
- Home top bar: app name, "car control on" pill and a glass settings button; a hint under the orb says the wheel
  button works too.

## 1.7.6: the Update button is back, and a silent Gemini says so
- **Self-update restored.** 1.7.5 was built without the update server's address, so it had no Update button. `build-voice.sh`
  now reads the address and this car's token from `signing/update.env` (kept beside the signing key, never committed) on
  every build, and warns loudly when a build has none. The app logs at start where its updates come from.
- **When Gemini does not answer.** If the session is open but the server answers nothing for two turns in a row, the
  driver now gets the error tone and a message (service busy or key quota) instead of the ordinary "done" tone.
- **Diagnostics.** A server message made only of fields the app does not read (an error, a new kind) is logged once per
  session instead of being dropped; the "no server response" line says how many messages the server sent at all.

## 1.7.8: the assistant finishes what it is saying
- **Replies were being cut off in mid-sentence.** On the Song PLUS the assistant's voice comes back into the microphone
  as loud as a person talking, and the "talk over the assistant" feature took it for the driver interrupting.
- **Talking over the assistant is now off unless switched on** (Settings → Conversation). Off, a reply is always
  finished; the steering-wheel button still stops it at once. It is off after the update whatever it was set to before.
- **For those who switch it on:** nothing counts as an interruption before a reply's echo has been measured; a reply
  whose echo is as loud as a voice cannot be interrupted by voice; the check that turns the reply down now waits for the
  turned-down sound to be heard before judging, and needs the microphone to stay near the level that tripped it.
- "Gemini did not answer" is only said when the server has answered nothing in the whole conversation.
- No 1.7.7 was released from this line (the number was used by a design preview).

## 1.7.9 (not released): a greeting that fits the moment, and a calming word
Built on 1.7.8 on the branch `dynamic-greetings`. Simulated in unit tests only; not yet heard on the car.
- **The greeting opens with a line chosen for the moment**, from 52 written by hand in English, French, Arabic and
  Tunisian Derja: the part of the day (early morning, morning, noon, afternoon, evening, late night), Monday morning,
  Friday evening, the weekend, the first start of the day, back later the same day, back after a long ride. The line said
  last time is never said again, nor any of the last fourteen while another fits. The assistant still says it in its own
  voice; Russian, Polish and Indonesian get the English line to say in their language.
- **Back within half an hour** (fuel, a shop): one line of welcome, and neither the time nor the summary of the car again.
- **One remark on a real reading** in the plain greeting (not the welcome summary, which already says the numbers): a low
  or a full battery, low fuel, a hot, cold or lovely day. Only a number the car reported is ever said; with no reading
  the greeting is the line, the time and nothing made up.
- **A calming word** (Settings → Car → the companion → "A calming word when driving fast", on by default): when the car has
  been at 130 km/h or more for a minute, at 150 at all, or the speed has jumped up and down by 35 km/h or more five times
  in five minutes on a fast road, the assistant says one short, warm line (sixteen of them, in the four languages).
  Never in the first three minutes of a trip, ten minutes of silence after the first and twenty after the second, three
  in a trip at most, not within three minutes of another remark, never during a conversation or a phone call. The
  companion's "how often" setting stretches the silences. The thresholds are in `CalmCoach.Config`.
- It is advice only: nothing here commands the car, changes a safety system or keeps the head unit awake. The speed is
  read as before, once every thirty seconds, so a single hard push on a pedal is not seen — only speed over time.
- What is remembered for this (when the car last moved, when the driver was last greeted, which lines were said) stays
  in the app's own settings on the head unit.

## 1.7.10 (not released): answers are heard to the end, and a friendlier greeting
Built on 1.7.9 (branch `dynamic-greetings`) on the branch `voice-fix-cutoff-greeting`. Unit-tested only; not yet heard on the car.
- **Long answers no longer stop in the middle.** The socket handed the conversation its events through a buffer of 64
  that dropped, without a trace, whatever did not fit. Audio is handed to the speakers at the speed it is spoken and
  Gemini sends it several times faster, so any answer longer than a few seconds overflowed it: the rest of the answer
  (and sometimes its "turn complete") was thrown away. The buffer is now unbounded, and a dropped event is logged.
- **The listener is in place before the server can speak**, so the first words of a greeting are not lost.
- **The end of a reply is judged by the speakers, not by a clock.** The time left is the larger of the old estimate and
  the track's own playback position, and ending a conversation (after the greeting, a goodbye, "play music") waits a
  further 0.4 s for the car's own audio path before the track is flushed. The last word was being cut there.
- **A link that drops in the middle of an answer finishes the answer** on the new (resumed) session, from where the driver
  stopped hearing it, once per answer, instead of going straight back to listening. It is told not to run any command
  again, and nothing is asked when no audio had arrived yet (a function call might be in progress).
- **The greeting sounds like a person, not a dashboard.** No clock time. The welcome summary no longer reads out the
  battery, both ranges, their total and both temperatures: it says only what needs attention (low battery, low electric
  range, low fuel, an open window or the sunroof, a hot or cold cabin), today's weather in a few words, and at most one
  offer. The driver's name (Settings → Assistant → Names, or a remembered note) is used once when it is known. The model
  is asked for a relaxed pace with small pauses between sentences. An open window is only mentioned: nothing is closed.
- Version 1.7.10 (10710999).

## 1.7.11 (not released): never during a phone call, offline phrases, fewer ways to cut an answer
Built on 1.7.10 on the branch `voice-fix-cutoff-greeting`. Compiled and unit-tested on the build server; not yet heard on the car.
- **Never during a phone call.** A call is seen from the audio mode (ringing, in a call, in communication), the car's
  Bluetooth hands-free profile (a call on the paired phone, its audio connected) and, when Android allows it, the phone
  call state. The assistant does not start (wheel button, greeting, offline command) while a call rings or goes on; a call
  that starts during a conversation ends it at once, without a tone, and lets go of the microphone first; the microphone
  is never reopened into a call; no tone is played into a call. The app only reads the call state: nothing here changes a
  call. (New permissions: READ_PHONE_STATE, granted over the car's ADB link when car control is on, and BLUETOOTH on
  Android 11 and older.)
- **Cut-off review, new fixes.**
  - A network stall in the middle of an answer was taken for the end of it on the voice channel: the track was let go and
    the next words opened a new one, and the car, switching its amplifier back, swallowed them. While an answer is still
    coming, a gap is now only a gap.
  - The server's context window is now a sliding one, so a long conversation is no longer ended by the context limit in
    the middle of a sentence.
  - A resumption handle the server turns down is no longer retried for the whole nine-second window ("connection lost"
    after a long silence): a fresh session opens at once and the cut answer is still finished.
  - A session the server closes is picked up only when that can work (a refused key or used-up quota is said, not looped),
    and within the same budget as other failures.
  - A "go away" from the server while the driver has not started speaking moves to a new session at once, instead of
    letting the old one close in the middle of what is said next.
  - The "no answer" timer no longer flushes a reply that is still playing when it ends the conversation.
- **Offline phrases** (Settings → Assistant, on by default, with "Clear cached phrases"): short, fixed phrases (hellos for
  each part of the day, closers, "done", "the windows are closed", "I can't reach the internet right now"…) are kept on
  the car as Gemini spoke them, with their text, language and voice, up to 8 MB and for 60 days. They are kept the first
  time the assistant says one of them online, and, when the car is on Wi-Fi and idle, the missing ones are fetched in the
  assistant's voice. Without internet the greeting and the confirmation of offline car commands are made only of these
  phrases; "done" is said only when the car read the new state back ("sent to the car" otherwise). With nothing cached the
  head unit's own speech engine says one short line where the head unit has one. Never kept: anything said in a conversation,
  and anything with a digit, an address, an e-mail or a web address.
- **The greeting never sends a command to the car**: until the driver has said something, only reading functions (and
  ending the conversation) are carried out. Ten more opening lines (62 in all) in the four languages, and the delivery asks
  for a person who is glad to see the driver, in their own words each day, under thirty words.
- Version 1.7.11 (10711999).

## 1.7.12 (not released): speaks offline in its own voice, a warmer tone, a tactile UI
Built on 1.7.11 on the branch `voice-fix-cutoff-greeting`. Compiled and unit-tested on the build server; not yet heard on the car.
- **Offline spoken answers (the dynamic voice cache).** Beyond the 27 fixed phrases, the assistant now keeps the real
  audio of the *general* answers it actually speaks — a fact, a bit of small talk, "you're welcome" — keyed by the
  answer's own words, its language and its voice, and found again by the question that was asked. Without internet, if
  the driver asks something that was answered before (or asks it a slightly different way), the assistant replays its own
  voice for it instead of the car's flat speech engine; the banner shows it is offline and from memory. The store is
  bounded three ways (24 MB, least-recently-used first; 30 days; one clip at most twenty seconds) and several phrasings of
  the same question share one clip. **Never kept:** anything with a digit (a reading, a time, a price), an e-mail, a web
  address or a street; anything with a personal word (a name, a contact, a message, an appointment, a password) in
  English, French or Arabic; the driver's own names (theirs, the car's, the assistant's) and anything the assistant was
  asked to remember; and anything from a real conversation that is not a self-contained general question. Matching is
  precise on purpose — all the content words of the shorter question must appear in the other, so "the capital of France"
  and "France" differ from "the capital of Spain" and no wrong answer is replayed. **Offline fallback order:** cached
  Gemini audio first, then the fixed-phrase cache, then a short line from the car's own speech engine, then a cached
  "I can't reach the internet right now". **New in Settings -> Assistant:** "Offline spoken answers" (on by default) and
  "Clear cached voice", which shows how many answers are kept and how much room they take. Covered by new unit tests for
  the matching, the eviction and the privacy filter (`VoicePrivacyTest`, `VoiceCacheStoreTest`).
- **Warmer, more natural answers.** The model is now asked to answer in one or two spoken sentences the way a calm,
  friendly person speaks — the question first, warmly and without filler — and to treat a brief follow-up as part of the
  same thread, using what was just said instead of making the driver repeat themselves.
- **Honest car-action confirmations.** It confirms an action is *done* only when the car read the new state back; when
  the car only accepted the command without a read-back it says it has been *sent*. It calls a car function only for what
  the driver actually asked, and never sends a command on its own.
- **A tactile, consistent UI.** The app's own screens share one small motion vocabulary (`ui/theme/Motion.kt`): a quick,
  subtle scale-down under the finger on every button and tappable row — the only sign a tap landed on a screen with no
  physical click — and a strong ease-out for enters and exits, nothing growing from nothing. All of it switches off at
  once when the driver turns animations off (Settings -> App -> Appearance), so a "repeat" tap is never slowed. The four
  assistant languages and the wheel-button flow are unchanged.
- Version 1.7.12 (10712999).

## 1.7.13 (not released): speak outside the car, a driving suggestion, and an experimental wake word
- **Speak outside on command.** A new `IntercomReceiver` plays a prepared clip when the server/agent side asks. The
  broadcast is `am broadcast -n com.bydassistantng.songplus/.IntercomReceiver --es id <clipId> --ei vol <10-100>
  --ez drv <bool> [--ez outside <bool>]`. By default the clip is heard in the cabin, exactly as before. With
  `--ez outside true` it is played on the car exterior (AVAS) speaker instead, reusing the existing exterior-speaker
  helper (`OutsideSpeakerHelper` / `ExteriorSpeakerSwitch` / `OutsideSpeakerSession`) rather than a new audio path.
  Guarded three ways: parked only (never over the pedestrian warning while moving, nor when the car speed cannot be
  read); time-capped (the clip plus a small margin, never past the helper 60 s hard limit); and always restored (the
  exterior speaker and the cabin mute state it changed are put back on a normal finish, on error and on timeout
  alike). On a car that does not name the exterior-speaker feature the way it was verified, outside playback is
  refused with a clear reason rather than falling back to indoor audio. The `outside` extra is fully
  backward-compatible: absent or false behaves exactly as today. New unit tests cover the routing, the parked-only
  refusal, the auto-restore on finish and on error/timeout, and the not-available path (`IntercomCommandTest`,
  `OutsideClipGuardTest`, `OutsideClipPlaybackTest`).
- **A short driving suggestion in the greeting.** The drive coach (`DriveAnalysis` / `DriveMonitor` / `RideStyle` /
  `DriveTips`) adds at most one short, gentle eco or comfort note from recent drive samples, in all four assistant
  languages, never a safety lecture while driving. It follows the existing Drive coach switches in Settings.
- **An experimental wake word (off by default).** Say the car name to start a turn hands-free instead of pressing the
  steering-wheel button (`WakeWordController` / `WakeWordMachine`, on-device keyword spotting with sherpa-onnx; nothing
  is sent anywhere). Off until switched on in Settings -> Conversation, and clearly marked experimental: always-on
  listening needs a microphone permission that is not confirmed on this head unit. It keeps its own small recording
  that yields to the assistant the moment a turn starts, so the stabilised conversation audio of 1.7.8-1.7.12 is left
  untouched while the word is off, and the detector simply reports no wake word on a unit whose processor the engine
  was not built for.
- Version 1.7.13 (10713999).
