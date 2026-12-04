# Burger Studio Lab: start here

คู่มือสำหรับ Claude ที่เปิดหน้าใหม่มาทำงาน Burger ต่อ อ่านไฟล์นี้ก่อน แล้วอ่านอีก 2 ไฟล์ก่อนเริ่มงานทุกครั้ง:

1. `.claude/skills/makerhip-working-rules/SKILL.md`: how to work with the owner (Maker Hip). Follow it.
2. `.claude/skills/makerhip-working-rules/DECISIONS.md`: what is already decided. Do not ask again.

The owner is Thai, a designer, not a coder, and works on an Android tablet. Answer in Thai, short, step by step.

## The 3 project files (the owner's rule, 30 Nov)

Read `docs/project/2-DEV.md` first (and `3-NEXT.md` when needed). `1-CORE.md` is the settled main structure: do NOT
read it when working on other parts; open it only when the work needs it. This file and DECISIONS.md stay as the full
record; read them in full only when truly necessary. At the end of every round update `2-DEV.md`; move something
into `1-CORE.md` only when the owner says "โอเค".

## What this is

Burger Studio is an Android groovebox app (Kotlin, about 29 000 lines, no Compose) that plays together with the
M-VAVE FM-1 and with Maker Hip's STACK firmware (repo `perawoga2-coder/stack`). The "Lab" line (3.x) is the one in
work. The package name stays `com.example.fm1burger` so updates install over earlier versions.

- Work branch: `ccr-94587bba-xqg4fh`. Never push to `main` without the owner's word.
- Version: `build.gradle.kts`, `versionCode` and `versionName` (`3.66-lab`, code 96 at the time of writing). Every
  build that goes to the owner gets a new version.
- The owner's site (repo `Fm1sampa`, `web/makerhip/`: `apps.json`, `index.html`, `download/index.html`) offers
  Burger 3.67 and 16 Track 0.12 (28 Nov). Change the buttons only when the owner says.

## Build and check (the order of work)

1. **A bug: write a failing check first** (in `tools/vacuum_check/VacuumCheck.kt` where it fits).
2. **Compile for a plain JVM and run VacuumCheck** (no Android SDK is needed; see `tools/vacuum_check/README.md`).
   Needs from Maven Central: `kotlin-compiler-embeddable` 1.9.24 with `kotlin-stdlib` 1.9.24, `kotlin-reflect`,
   `annotations-13.0`, `kotlin-daemon-embeddable` 1.9.24, `trove4j`, `kotlin-script-runtime` 1.9.24, and
   `org.robolectric:android-all` (the Android classes). The `R` stub is `tools/vacuum_check/stub/R.kt`.

       java -cp <compiler jars> org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -nowarn -no-reflect -no-stdlib \
         -cp android-all.jar:kotlin-stdlib-1.9.24.jar -d out \
         src/main/java tools/vacuum_check/stub/R.kt tools/vacuum_check/VacuumCheck.kt
       java -cp out:android-all.jar:kotlin-stdlib-1.9.24.jar VacuumCheckKt tools/vacuum_check/stack_song.txt

   It must end with `ALL OK`.
3. **Commit and push** to the work branch (only when the owner asked for the work).
4. **Build the APK on GitHub**: run the workflow `build.yml` (workflow_dispatch) on the work branch. It publishes a
   pre-release `v<versionName>` with `burgerstudio-lab-v<version>-debug.apk`.
5. **Check the APK** before giving the link: download it from the release, then
   - the APK's key (see "The signing key" under Known: check the v2 signing block): SHA256 must be `F3:D4:…:EA:44:90`
     (the Maker Hip release key since 3.66; `B7:C6:…:3D:B6` is the old public key, no longer used), and
   - the version in the manifest must be the new one.
6. **Give the owner the link** (in a code block, to copy).

## Never

- **Never tell the owner to install an older APK over a newer one.** Android refuses it or the app crashes on start;
  the owner nearly lost work this way (3.61 over 3.62). To go back, fix forward with a new version.
- Never put a token, password or key into a file, a commit or a message. Secrets belong in GitHub Secrets only.
- Never send the owner's private data (email and the like) to any outside service.

## Map of the code (the parts most work touches)

| File | What |
|---|---|
| `Model.kt` | `Cfg` (STEPS 128 = 8 bars), `Pat` (length, meter, bars), the data of tracks, pads, steps |
| `Engine.kt` | the audio engine: tracks, pads, mix, the limiter on the master (since 3.59) |
| `StepEditor.kt`, `PrepareBar.kt`, `StepsScreen.kt` | the STEPS window and its bar buttons (1 to 8) |
| `Vacuum.kt` | VACUUM: pulls the whole STACK song off the FM-1 (`VacuumPlan`, `VacuumApply`; CLEAR EVERYTHING, LANES 1-8, DIRECT SPLIT) |
| `BurgerSong.kt`, `BurgerVacuum.kt` | VACUUM for the Burger Studio firmware (3.85): read-only reads of INFO / TRACK / TRACK_STEP (`BurgerDump`, off the tablet: `tools/vacuum_check/BurgerCheck.kt`), the plan (`BurgerPlan`), steps on lanes 1-4 with no sound (`BurgerApply`) |
| `StackSong.kt` | STACK's dump record: parse, unpack 7-to-8, the tracks; since 3.64 up to 4 pages of steps (STACK 4.16-beta) |
| `Fm1SampleLink.kt`, `MidiLink.kt`, `DeviceHub.kt` | USB MIDI to the FM-1: send samples to MY 1-3, erase a slot, the dump |
| `Parts.kt`, `TakeAll.kt`, `SongScreen.kt` | song parts Q1-Q6, TAKE ALL, the song list |
| `Store.kt`, `Project.kt` | saving; files live in the app's private storage (samples, inbox, mixes, stems, parts, drumedit) |
| `MainActivity.kt`, `HomeScreen.kt` | the app's frame, Home and its lanes |
| `Backup.kt` | 3.65: BACKUP EVERYTHING / RESTORE (Setup page): files/ and shared_prefs/ in one zip; restore stages first, then the app closes without saving |

The STACK side of VACUUM is documented in `stack/docs/PROTOCOL.md` of the `stack` repo (command 30: SONG, 31/32:
the loop).

## Known

- Every pattern length 1, 2, 4, 8 bars works since 3.63 (3.62's STEPS window showed buttons 5-8 on any length).
- A STACK song of N pages goes into Burger bar b = STACK page (b mod N); a shorter Burger pattern says which bars did
  not come (3.64).
- **The signing key (since 3.66, 28 Nov):** every build is signed with the **Maker Hip release key** from GitHub
  Secrets (`RELEASE_KEYSTORE_B64`, `_2`, `_3`, `RELEASE_PASSWORD`, alias `makerhip`; SHA-256
  `F3:D4:07:4B:5E:5A:73:10:72:B9:92:43:4B:09:85:F8:C3:76:DB:F4:B7:6F:A7:5E:B6:44:5F:BE:AF:EA:44:90`), the same key in
  16 Track's repo. CI stops when the key is missing or the APK is signed with another. The package is
  `com.makerhip.burgerstudio.lab` (16 Track 0.12: `com.makerhip.track16.studio`), both registered in the owner's
  Android Developer Console (account "Nume", Full) with that fingerprint. The INBOX has new names: authority
  `com.makerhip.burgerstudio.inbox`, permission `com.makerhip.studio.permission.INBOX`. The old pair
  (`com.example.burgerstudio.lab` / `com.makerhip.track16`, old public debug key `B7:C6:…:3D:B6`) installs beside it;
  work moves over by BACKUP (3.65 / 16 Track 0.11) and RESTORE. Check the APK's key from its v2 signing block (16
  Track's APK has no v1 signature, keytool -printcert shows nothing). `.github/workflows/key-check.yml` prints the
  fingerprint of the key in Secrets.

## Waiting (the owner's words, not yet work)

- A Burger emulator on the web / in the Firmware Hub: wait until after the Burger feature upgrade "when the token is
  updated" (options given: a link in the card; an intro panel on STACK's emulator page; a real web port).
- An AI helper in the app that does the work by chat ("move this file there, lower that"): talked about only.
  Options found: a chat panel in the app on an AI API (works now); Android AppFunctions so Gemini can call the app
  (Android 16+, in preview in 2026). Build the app's list of commands first: both ways use it.
- Folders a project (Samples, Patterns, Mixes, Stems, FM-1): talked about only; it changes how files are kept and
  must move the owner's files without losing any.
