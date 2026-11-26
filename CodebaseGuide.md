# PDVoiceCare codebase guide

This guide describes the current Android code and its Supabase contract. Start with [Readme.md](Readme.md) for installation and a quick walkthrough. The app uses Kotlin, Android Views, XML resources, and a single `:app` module.

## Dynamic clinician integration

Apply `supabase/migrations/202611150001_dynamic_clinician.sql`, then `202611150002_patient_provisioning.sql`, then `202611180001_tremor_analysis.sql` to an existing database. The SQL later in this guide is the **baseline for a new database**; apply these migrations afterward rather than rerunning baseline creation against an existing project. Deployment steps are in Readme.md.

Clinician overview/history, session details, and goal editing now read Supabase data. `ClinicianViewModel` retains loads and plan saves across rotation. Plans contain 1–20 distinct phrases (at most 500 characters each), with a matching daily quota and clinician-assigned target. Optimistic concurrency uses `practice_plans.updated_at`. Existing session targets and `plan_phrases` provide historical snapshots. A day's quota is established by its first saved session and does not change when its current plan is edited.

`PracticeHistory.kt` contains saved session/attempt/daily-progress models and the equal-weight average of the latest seven valid session means. The patient dashboard shows the same statistic. Missing readings remain missing.

`AddPatientFragment` and `AddPatientViewModel` call the same project's `create-patient` Edge Function. The function verifies the Auth token, requires a clinician profile, and derives patient assignment from that verified account. Server-only provisioning helpers create profile/plan/request records transactionally and allow safe retries after an uncertain Auth response. Temporary passwords are not persisted by the screen. Keep both platform JWT verification and handler authorization enabled.

Tremor summaries now show saved offline classifications for the latest/selected session. Feedback previews remain demonstration content. Shared semantic colors distinguish metrics, targets, notices, and actions in light and dark themes. Clinician refresh is an icon beside the page heading. Patient progress shows recorded voice-level history and limits detailed recent-session cards to the latest five.

## Project map

Production code is under `app/src/main/java/com/example/final_project`. Packages group files by responsibility; the patient practice screen has its own package because it coordinates recording, speech services, and session state.

```text
final_project/
├── Readme.md
├── CodebaseGuide.md
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/  # tremor model and both required preprocessing JSON files
│       │   ├── java/com/example/final_project/
│       │   │   ├── MHealthApplication.kt
│       │   │   ├── audio/
│       │   │   ├── data/
│       │   │   │   ├── demo/
│       │   │   │   ├── model/
│       │   │   │   ├── remote/
│       │   │   │   └── repository/
│       │   │   ├── motion/
│       │   │   ├── navigation/
│       │   │   ├── session/
│       │   │   └── ui/
│       │   │       ├── auth/
│       │   │       ├── home/
│       │   │       ├── patient/
│       │   │       ├── practice/
│       │   │       ├── clinician/
│       │   │       ├── common/
│       │   │       └── theme/
│       │   └── res/
│       │       ├── layout/
│       │       ├── navigation/
│       │       ├── menu/
│       │       ├── drawable/
│       │       ├── values/
│       │       └── values-night/
│       ├── debug/  # isolated debug activity, manifest and recording/benchmark helpers
│       ├── testDebug/  # unit tests for the debug-only helpers
│       ├── test/java/com/example/final_project/
│       └── androidTest/java/com/example/final_project/
└── gradle/
    ├── libs.versions.toml
    ├── gradle-daemon-jvm.properties
    └── wrapper/gradle-wrapper.properties
```

### Application, accounts, and navigation

| File | Responsibility and connections |
| --- | --- |
| [MHealthApplication.kt](app/src/main/java/com/example/final_project/MHealthApplication.kt) | Creates the shared account and speech repositories on demand, using the same Supabase client. Applies the saved appearance preference. |
| [SupabaseProvider.kt](app/src/main/java/com/example/final_project/data/remote/SupabaseProvider.kt) | Holds the Supabase URL, publishable key, Auth configuration, and Postgrest plugin. Auth storage loading/saving and token refresh are enabled; Android lifecycle callbacks are disabled to keep the active session during backgrounding. |
| [AppUser.kt](app/src/main/java/com/example/final_project/data/model/AppUser.kt) | Defines account fields and the `PATIENT`/`CLINICIAN` roles. Account IDs are Supabase Auth UUIDs. |
| [SupabaseUserRepository.kt](app/src/main/java/com/example/final_project/data/repository/SupabaseUserRepository.kt) | Signs in/out, restores saved sessions, reloads readable profiles through `loadSignedInUser()`, changes temporary passwords, and caches account assignments for navigation. |
| [DemoSession.kt](app/src/main/java/com/example/final_project/session/DemoSession.kt) | Holds the real signed-in profile in memory. After process restart it is rebuilt from the saved Auth session and fresh profiles. It does not itself persist credentials; its name comes from the earlier demo implementation. |
| [SessionRouter.kt](app/src/main/java/com/example/final_project/navigation/SessionRouter.kt) | Routes between login, password change, and home; also coordinates logout and clears the activity back stack. |
| [MainActivity.kt](app/src/main/java/com/example/final_project/ui/auth/MainActivity.kt) | Restores a saved account before password login, handles its 15-second timeout/retry dialog, and provides the login form and validation. |
| [ChangePasswordActivity.kt](app/src/main/java/com/example/final_project/ui/auth/ChangePasswordActivity.kt) and [PasswordChangeViewModel.kt](app/src/main/java/com/example/final_project/ui/auth/PasswordChangeViewModel.kt) | Password form and the update operation retained across activity recreation. |
| [HomeActivity.kt](app/src/main/java/com/example/final_project/ui/home/HomeActivity.kt) | Hosts role-specific navigation, the toolbar, bottom navigation, and screen access checks. |
| [Appearance.kt](app/src/main/java/com/example/final_project/ui/theme/Appearance.kt) | Persists the light/dark/system preference in SharedPreferences. |

### Patient practice and audio

| File | Responsibility and connections |
| --- | --- |
| [SpeechPractice.kt](app/src/main/java/com/example/final_project/data/model/SpeechPractice.kt) | Defines `PracticePlan`, `PracticeAttempt`, and `PracticeSession`. Computes distinct phrase counts from attempts. |
| [SpeechMeasurement.kt](app/src/main/java/com/example/final_project/audio/SpeechMeasurement.kt) | Pure Kotlin frame/RMS calculations, room suitability checks, VAD-mask median scoring in `scoreSpeech()`, legacy level-gate scoring in `score()`, feedback outcomes, word matching, and shared `SpeechSettings`. |
| [SpeechDetector.kt](app/src/main/java/com/example/final_project/audio/SpeechDetector.kt) | Wraps WebRTC VAD 2.0.10 for 20 ms PCM16 frames at 16/48 kHz. Each capture gets a fresh native detector that must be closed. |
| [PcmRecorder.kt](app/src/main/java/com/example/final_project/audio/PcmRecorder.kt) | Owns `AudioRecord` and the per-capture detector, collects a level and speech flag for each complete frame, reports live levels, and releases both native resources. Keeps optional raw PCM only in memory. |
| [OfflinePhraseRecognizer.kt](app/src/main/java/com/example/final_project/audio/OfflinePhraseRecognizer.kt) | Legacy helper, not called during practice. Sends finished PCM to an on-device recognizer, requests segmented recognition, joins returned segments, and accepts nonempty ordinary final results. Handles compatibility, a 10-second timeout, cancellation, pipe cleanup, and `PracticeASR` diagnostics. |
| [SpeechPracticeRepository.kt](app/src/main/java/com/example/final_project/data/repository/SpeechPracticeRepository.kt) | Loads plans/history, builds JSON payloads, keeps pending saves, calls the save RPC, and reads daily progress. |
| [PracticeViewModel.kt](app/src/main/java/com/example/final_project/ui/practice/PracticeViewModel.kt) | Owns the practice state machine, active capture job, room estimate, attempts, timing, and frozen final save payload. Exposes `StateFlow` to the fragment. |
| [PracticeFragment.kt](app/src/main/java/com/example/final_project/ui/practice/PracticeFragment.kt) | Builds the practice UI, requests permission, coordinates read-aloud, renders state/meter updates, and pauses recording with the screen lifecycle. |
| [PatientDemoFragment.kt](app/src/main/java/com/example/final_project/ui/patient/PatientDemoFragment.kt) | Loads real patient plans, session history, and daily progress for the home/history/calendar views. Parses offset timestamps with `OffsetDateTime` and logs refresh stages/errors under `PracticeProgress`. Some feedback content still uses demo fixtures. |

### Shared UI and retained demo code

| File | Current use |
| --- | --- |
| [ClinicianDemoFragment.kt](app/src/main/java/com/example/final_project/ui/clinician/ClinicianDemoFragment.kt) | Uses real assignments, session history, attempts, charts, and saved practice plans. Feedback remains a demo preview. |
| [ClinicianChartView.kt](app/src/main/java/com/example/final_project/ui/clinician/ClinicianChartView.kt) | Draws the clinician charts with Canvas. |
| [DemoViews.kt](app/src/main/java/com/example/final_project/ui/common/DemoViews.kt) | Shared programmatic UI helpers. The scripted demo voice meter in this file is separate from the real practice meter. |
| [ScreenFragment.kt](app/src/main/java/com/example/final_project/ui/common/ScreenFragment.kt) | Shared account/settings pages and placeholder screens. |
| [DemoContent.kt](app/src/main/java/com/example/final_project/data/demo/DemoContent.kt) | Demo records, display models, and helpers still used by some screens. Patient history adapts real database rows to its existing display model. |
| [DemoUserRepository.kt](app/src/main/java/com/example/final_project/data/repository/DemoUserRepository.kt) and [users.json](app/src/main/assets/users.json) | Retained local account fixtures. The application now uses `SupabaseUserRepository` for authentication. |
| [PlaceholderActivity.kt](app/src/main/java/com/example/final_project/ui/home/PlaceholderActivity.kt) | Earlier placeholder activity; not registered as an active activity in the current manifest. |

Do not use a display ID synthesized for a `DemoContent.SessionRecord` as a database session UUID. For persistence, the UUID from the actual practice model/payload identifies the session.

### Resources and build files

- [AndroidManifest.xml](app/src/main/AndroidManifest.xml) registers the application/activities, Internet and recording permissions, optional microphone hardware, and TTS/recognizer service discovery.
- [patient_navigation.xml](app/src/main/res/navigation/patient_navigation.xml) and [clinician_navigation.xml](app/src/main/res/navigation/clinician_navigation.xml) define destinations and arguments. Related bottom-navigation items are in `res/menu`.
- `res/layout` contains the XML activity/screen layouts. Shared helpers and several feature screens also build Views in Kotlin.
- [strings.xml](app/src/main/res/values/strings.xml) contains the app name and shared UI copy; `navigation_strings.xml` contains navigation labels. Some practice messages currently live in the practice Kotlin files.
- `res/values` and `res/values-night` contain colors/themes. Drawables hold icons and shape resources.
- [libs.versions.toml](gradle/libs.versions.toml) centralizes library versions. The app uses Supabase-kt `3.2.6` with Auth/Postgrest, Ktor OkHttp `3.3.1`, and `com.github.gkonovalov.android-vad:webrtc:2.0.10`. [settings.gradle.kts](settings.gradle.kts) allows JitPack for this VAD dependency group.
- [app/build.gradle.kts](app/build.gradle.kts) configures API 37, minimum API 24, Java 11 source compatibility, desugaring, and dependencies. [gradle-daemon-jvm.properties](gradle/gradle-daemon-jvm.properties) separately requests Java 25 for Gradle.

## Startup and sign-in flow

```mermaid
flowchart TD
    A[Application: shared repositories and appearance] --> B[MainActivity]
    B --> C[Restore saved Auth session]
    C --> D[Load RLS-visible profiles]
    C --> E[No saved session: login form]
    E --> F[Supabase email/password sign-in]
    F --> D
    D --> G[DemoSession: current profile]
    G --> H[SessionRouter]
    H --> I[First-login password screen]
    H --> J[HomeActivity]
    I --> J
    J --> K[Patient navigation]
    J --> L[Clinician navigation]
    K --> M[PracticeFragment and PracticeViewModel]
    M --> N[SpeechPracticeRepository]
    N --> O[Supabase tables, view, and save RPC]
```

Supabase Auth saves and loads session tokens through its session manager; the entered password is not stored by this implementation. `autoLoadFromStorage`, `autoSaveToStorage`, and `alwaysAutoRefresh` are true. `enableLifecycleCallbacks` is false, so backgrounding does not clear the active SDK session and start a storage reload on resume.

An Auth account needs a readable `profiles` row with the same UUID. On cold startup, `MainActivity.restoreSavedSession()` waits for Auth initialization and reloads the profile/assignments through `SupabaseUserRepository.restoreSession()` and `loadSignedInUser()`. The form is disabled during this lookup. A successful result populates `DemoSession` before normal role/first-login routing. With no saved session, the login form becomes available.

Restoration is bounded by 15 seconds. A temporary profile/connection failure offers retry or the login form without deliberately clearing saved tokens. An invalid or revoked session can still require password sign-in. A manual `authenticate()` starts a new login by clearing the prior session, so it must not be used as the restore method.

New logins and restored sessions load all profiles allowed by row level security (RLS). Other users' email addresses are not in public profiles; the current account gets its email from Auth. Assignments are cached until another login or profile reload, including a cold-start restoration. Navigation checks improve screen behavior; RLS controls backend access.

For temporary-password accounts, Auth password update happens first and clearing `profiles.first_login` happens second. These are separate requests: if the second fails, the password may already have changed. The flag controls onboarding; it is not a server-enforced password-change rule.

Logout clears the app profile immediately. The repository attempts server sign-out for up to five seconds and always clears the SDK session, its saved storage, and the account cache during cleanup. Saved sign-in restores credentials across process restarts; it does not restore an unfinished practice session or provide offline plan/history access.

## Practice state and lifecycle

`PracticeViewModel` owns the session. `PracticeFragment` owns the screen and TTS service. `PcmRecorder` owns the microphone. Keeping these responsibilities separate makes it easier to tell whether an issue comes from UI state, audio capture, or backend saving.

| Phase | Meaning |
| --- | --- |
| `LOADING` | Retry this account's pending saves and load its plan. |
| `SETUP` | Explain phone placement and request/check recording permission. |
| `QUIET` | Capture two seconds and estimate the room background. |
| `READY` | Setup passed; wait for Begin practice. |
| `ATTEMPT` | Capture the current phrase, with optional narration first. |
| `RESULT` | Show the speech-level result immediately and enable retry/continue. |
| `SUMMARY` | Freeze the final session and save/retry it. |
| `ERROR` | Plan loading failed; offer retry/back. |

`paused` is a separate flag, so a completed result can remain visible during a pause. Pausing during the room check returns to setup. Pausing during an unfinished phrase discards its partial audio. A completed measurement remains in the attempts list when practice is paused.

A plan is loaded once for a run. Its target and assigned phrase list are copied into the final session and attempts, so changing a plan later does not rewrite an older result. The room check is excluded from practice attempts and daily totals.

### Read-aloud and microphone ownership

1. During an active phrase attempt, the fragment stops/discards partial recording before narration.
2. It uses an available offline English TTS voice.
3. For an unpaused attempt, it waits for the current narration callback and `promptTailMs` delay before starting a fresh recording.
4. While paused or viewing a result, Hear phrase plays narration without restarting the microphone. A paused attempt needs an explicit Resume.
5. Narration IDs and generation counters prevent an old callback from restarting a newer or paused attempt.

`beforePrompt()` can prepare narration while paused without changing the paused flag. Losing the foreground is different from tapping Pause within the visible screen: `onPause` stops narration as well as capture when leaving, locking, or recreating the screen.

The recorder stops/releases `AudioRecord` and closes its `SpeechDetector` on success, cancellation, or failure. Unfinished buffers are discarded. Permission is checked when needed rather than assumed to remain granted.

Back to Home stops narration, pauses capture, and pops to the existing patient Home destination. If Home is absent from the active stack, it navigates there with `restoreState = false`. This avoids restoring the finished practice screen through bottom-tab saved state. The summary's Home button is disabled while a save attempt is running; a failed upload leaves the pending file available for retry.

The ViewModel keeps state through normal configuration recreation. It does not restore an unfinished session after process death. Pending files are written when a finalized session is saved; they are not an automatic draft of every in-progress attempt.

### Timing and concurrency

`operation` in the ViewModel identifies the currently valid capture. Cancelling increments it, so old meter/capture callbacks cannot update a later attempt. The recorder also serializes microphone access.

Active duration uses `SystemClock.elapsedRealtime()` and excludes pauses. UTC timestamps identify session/attempt times. `practiceDate` and `zoneId` capture the patient's local day at session start; the whole session is grouped under that day.

## Measurement and feedback

The active practice flow uses offline WebRTC VAD to choose speech frames. The room background is still measured, but its margin no longer filters the frames used to score speech.

1. Capture mono PCM16 at 16 kHz, with 48 kHz as the supported fallback. Reuse the selected rate and audio source within the run. 44.1 kHz is not offered because this detector does not accept it directly.
2. Prefer `UNPROCESSED` when advertised by the device, otherwise use `VOICE_RECOGNITION`. Disable available AGC, noise suppression, and echo cancellation effects that the recorder can control.
3. Split into complete 20 ms frames: 320 samples at 16 kHz or 960 at 48 kHz.
4. For every frame, divide samples by 32,768, subtract the frame mean, calculate RMS, and convert using `20 * log10(max(RMS, 0.000001))`. Digital silence reaches the numerical floor of −120 dBFS.
5. Feed the same original PCM frame to `SpeechDetector` and store its boolean decision alongside the dBFS level. The detector does not normalize or rewrite measured samples. A new detector is created for each capture, including the quiet-room recording.
6. During the two-second room recording, take the median of all quiet-frame levels. If `background + noiseMarginDb >= assigned target`, repeat setup in a quieter room. The current room margin is 10 dB.
7. During each practice attempt, `scoreSpeech()` retains finite levels whose corresponding VAD flags are true. It requires at least 200 ms of detected speech, then reports their median; otherwise the level is `null`.
8. Compare that unrounded median with the saved target. Display rounding does not affect outcomes.

The room check proceeds directly to READY when it passes. It never changes the target or counts toward practice. Detector behavior for soft voices and background sounds still needs handset validation; a VAD decision is not a guarantee that a frame contains the intended speaker.

`SpeechMeasurement.score()` remains as the older level-gate implementation for reference/tests. The running ViewModel uses `scoreSpeech()` for practice scoring. Keep these paths distinct when debugging.

The saved `cutoffDbfs` is now a room-suitability reference, not the speech-frame retention cutoff. `input_info.speech_level_gate_used = false` and `cutoff_role = room_suitability_only` make that distinction explicit. Historical recordings may have used the older gate; inspect each session's saved detector/scoring identifiers.

The live meter shows a rolling median of VAD-selected frames over the most recent 300 ms; during the quiet-room check it includes all frames. The final result is the median of VAD-selected frames, so these values need not match. The saved `mean_voice_level_dbfs` is an arithmetic mean of retained **frame dBFS values across attempts**, not the attempt median or a linear-power average. `speaking_time_meeting_target_percent` is the percentage of retained frames at/above target.

### Speech-level-only evaluation

Practice success and retry feedback depend only on the unrounded median level of VAD-selected speech frames. At least 200 ms of detected speech is still required. ASR is not run during practice, raw PCM is not retained for transcription, and Retry/Continue become available as soon as level scoring finishes. Read-aloud (TTS) remains available.

| Condition | Saved outcome |
| --- | --- |
| Too little retained audio | `no_reading` |
| Usable level below target | `below_target` |
| Usable level at or above target | `target_reached` |

New attempts save `transcript = null`, `wordsMatch = null`, and `recognitionStatus = "not_run"`. There is no missing-words or clarity feedback. Existing ASR columns and the historical `words_missing` outcome remain supported by the database so old sessions and queued uploads stay compatible; no migration is required for this evaluation change.

`OfflinePhraseRecognizer.kt` and `PhraseMatcher` remain as inactive helpers for possible future use. Their Android 13/model/provider requirements do not apply to the current practice flow.

### Settings to change after handset testing

The constants are together in [SpeechMeasurement.kt](app/src/main/java/com/example/final_project/audio/SpeechMeasurement.kt).

| Setting | Current value | What it controls |
| --- | --- | --- |
| `frameMs` | 20 ms | Frame size used by measurement and saved duration calculations. |
| `quietMs` | 2,000 ms | Initial background recording. |
| `minimumRetainedMs` | 200 ms | Required retained audio for a usable level. |
| `noiseMarginDb` | 10 dB | Room-suitability reference above background; does not select scored speech frames. |
| `rmsFloor` | 0.000001 | Avoids taking the log of zero. |
| `maximumAttemptMs` | 30,000 ms | Automatic recording limit. |
| `promptTailMs` | 300 ms | Delay after narration. |
| `recognitionTimeoutMs` | 10,000 ms | Legacy ASR helper timeout; unused during practice. |
| `maximumAttempts` | 3 | First attempt plus two retries. |
| `sampleRates` | 16,000 / 48,000 Hz | Capture rates supported by the current VAD wrapper. |
| `vadMode` | `NORMAL` | WebRTC VAD aggressiveness; start here when testing soft speech. |
| `vadSpeechDurationMs` | 0 ms | Additional speech-duration smoothing in the wrapper. |
| `vadSilenceDurationMs` | 0 ms | Additional silence-duration smoothing in the wrapper; native VAD decisions can still have internal persistence. |
| `defaultTargetDbfs` | −30 dBFS | Demo/reference value; the live session uses its database plan. |

Changing the room margin affects the room check rather than the speech-frame median. Changing VAD mode can change which frames count, so repeat the comfortable/soft/silence handset checks and inspect the saved frame decisions after tuning. Keep the 20 ms frame size coordinated with `SpeechDetector`'s fixed sample counts if changing it.

Set the patient's target and phrase list in the clinician's Edit practice goals screen. The SQL defaults and Kotlin reference phrases are separate copies; a loaded plan is authoritative. After applying the dynamic clinician migration, plans support 1–20 distinct phrases and at most three attempts per phrase.

## Offline motion classification

| File | Responsibility |
| --- | --- |
| [AccelerometerRecorder.kt](app/src/main/java/com/example/final_project/motion/AccelerometerRecorder.kt) | Requests raw `TYPE_ACCELEROMETER` at 100 Hz (10,000 μs), with a dedicated callback thread. Copies unmodified X/Y/Z in m/s² with monotonic sensor timestamps. Pauses invalidate stale callbacks and start a new continuous segment. |
| [TremorSettings.kt](app/src/main/java/com/example/final_project/motion/TremorSettings.kt) | Reads and validates the exported preprocessing contract. Both JSON assets are required at runtime. |
| [TremorProcessor.kt](app/src/main/java/com/example/final_project/motion/TremorProcessor.kt) | Pure timestamp handling, resampling, filtering, windowing and FFT feature extraction; accepts a predictor callback. |
| [TremorAnalyzer.kt](app/src/main/java/com/example/final_project/motion/TremorAnalyzer.kt) | Runs preprocessing and bundled LiteRT CPU inference on one worker thread. Creates, warms, reuses and closes model buffers on that thread. No model download or Play services initialization is needed. |
| [TremorAnalysis.kt](app/src/main/java/com/example/final_project/data/model/TremorAnalysis.kt) | Validated analysis/window models and JSON encoding. A score is preserved unchanged; classification is `score >= 0.5`. |
| [TremorChartView.kt](app/src/main/java/com/example/final_project/ui/clinician/TremorChartView.kt) | Binary step chart with positive intervals highlighted, elapsed session time on X, and 0/1 classification on Y. Adjacent windows connect; excluded intervals remain blank. |

### Asset contract and numerical pipeline

Keep `tremor_gru.tflite`, `tremor_preprocessing.json`, and `phone_preprocessing_settings.json` together in `app/src/main/assets`. The model JSON supplies feature order/means/standard deviations and input dimensions; the phone JSON supplies the exact 513-tap FIR and window/trim settings. Deleting either JSON prevents analysis. Bundled LiteRT is `2.3.0`, JTransforms is `3.1`, and the root Gradle build selects Kotlin `2.4.0` for LiteRT's metadata compatibility.

1. Anchor elapsed motion time to `SystemClock.elapsedRealtimeNanos()` at Begin practice. Use sensor timestamps rather than assuming the requested rate was delivered.
2. Split on pauses, invalid or non-increasing events, and gaps **greater than 0.1 seconds**. Never interpolate across these boundaries.
3. Align each segment to the session's exact 100 Hz grid. For faster native delivery, regularize jitter at the measured median native interval and apply a centered Blackman-windowed low-pass before downsampling (45 Hz cutoff, approximately 10 Hz transition). Linear interpolation uses the original timestamps.
4. Apply the exported **513-tap high-pass FIR** to each entire continuous axis with centered, single-pass convolution. This is neither causal filtering nor forward/backward filtering.
5. Remove 500 samples at each end. Keep only complete, nonoverlapping 500-sample windows. Approximately 15 seconds of uninterrupted samples are needed for the first five-second analysis window; partial tails are excluded.
6. For each window, take nine 100-sample frames starting at 0, 50, …, 400. Subtract each axis's own frame mean. JTransforms performs an **unnormalized 100-point FFT**, without tapering or zero-padding.
7. Combine powers as `P[k] = (2 / 10000) × Σaxes(re[k]² + im[k]²)`. At these settings, bin k is k Hz. Features, in order, are `log1p(sum(P[1..2]))`, `log1p(sum(P[3..7]))`, `log1p(sum(P[8..12]))`, `log1p(sum(P[13..20]))`, and `max(P[3..7]) / (sum(P[1..20]) + 1e-12)`; both endpoints are included.
8. Standardize each feature with the saved mean/std and write frame-major float32 input shaped `[1, 9, 5]`. Run every window independently. The exported model already includes sigmoid; do not apply another sigmoid or participant-level pooling.

The experimental threshold has not been validated against individually annotated tremor windows. The feature does not estimate tremor frequency, RMS or severity.

### Lifecycle, result storage and clinician display

Motion capture covers active practice, including the intervals between phrases, and stops on pause or loss of the practice screen. Setup audio is excluded. On finish, `PracticeViewModel` freezes the speech session, processes the in-memory motion capture, then releases raw samples before queuing the combined result. A bounded completion scope allows analysis/save to finish if navigation destroys the ViewModel while the process stays alive. Process death cannot recover an unfinished raw capture.

`TremorAnalysisJson` records pipeline version, model name, threshold, status, elapsed milliseconds, optional reason, and windows containing `start_ms`, `end_ms`, `score`, and binary `classification`. Intervals are half-open and exactly 5,000 ms long. Motion elapsed time includes pauses; the existing speech `duration_seconds` excludes them. Raw accelerometer samples never enter production session payloads or pending files.

The migration creates `practice_tremor_results` with patient/session ownership checks and session-based read visibility. The `security invoker` wrapper calls the existing speech save function, then inserts motion results atomically. Both speech and motion use the same stable payload fingerprint and retry queue. The original RPC remains available for legacy queued sessions without a `tremor_analysis` key.

The latest-session overview and selected-session detail use the same saved result. Any positive window shows **Possible tremor detected**; all-negative analyzed windows show **No tremor detected in analyzed data.** The UI shows positive/total windows and an experimental threshold label. No complete analyzed windows, unavailable sensors, failed inference, and old sessions without motion results show **Insufficient data** with context. Database load errors are displayed separately, never as negative classifications.

## Results, persistence, and daily totals

A session counts each phrase index once when any attempt has a usable reading. A target is counted once when any attempt reaches its saved level target. A words warning can coexist with a reached level target; the numerical target count uses level only.

`completed` means the patient finished the assigned phrase list, even if some attempts were soft or unusable. `ended_early` means they used End practice before finishing the flow.

The daily view counts distinct phrase **text** across saved sessions for the stored local date and caps totals at the daily goal. Retrying the same phrase does not increase the daily count. Editing phrase text during the day can change which texts are considered distinct.

### Backend contract

| Object | Purpose |
| --- | --- |
| `auth.users` | Email/password identities managed by Supabase Auth. |
| `profiles` | Account name, role, assigned clinician, and onboarding flag. UUID matches Auth. |
| `practice_plans` | One plan per patient: target, daily goal, and 1–20 phrase texts after the dynamic clinician migration. |
| `practice_daily_goals` | Patient/day snapshot of the goal and time zone. |
| `practice_sessions` | Session UUID, times, active duration, target/background/cutoff/input snapshot, status, and aggregates. |
| `practice_attempts` | Every finalized attempt: phrase/index/number/time, reading or NULL, target, frame data, optional transcript, and outcome. |
| `practice_daily_progress` | RLS-aware view for daily practiced/reached totals across sessions. |
| `save_vocal_practice(p_session jsonb)` | Original transaction for the day goal, speech session and finalized attempts; still used for older queued payloads. |
| `practice_tremor_results` | One immutable analysis JSON snapshot per session, with owner ID; stores no raw acceleration. |
| `valid_tremor_analysis(a jsonb)` | Validates pipeline metadata, five-second ordered/nonoverlapping intervals, score ranges and threshold-consistent classifications. |
| `save_vocal_practice_with_tremor(p_session jsonb)` | Calls the original speech RPC and inserts motion results in the same transaction, preserving authorization and retry fingerprints. |

Kotlin phrase indices start at zero; database `phrase_index` values start at one. Attempt numbers start at one in both places. dBFS values are stored as numeric values without display rounding. A missing level is JSON/database `NULL`, never `0`: zero dBFS means digital full scale.

The session's `input_info` JSON records recorder/measurement settings. New captures identify `detector = webrtc_vad_2.0.10` and `scoring = median_vad_speech_frame_dbfs_v1`, with VAD mode/smoothing, room-margin settings, and the room-only cutoff role. The repository adds `attempt_speech_frames`: an object keyed by attempt UUID, with one boolean per frame in that attempt's `frame_levels` array.

Attempt rows store `frame_ms` and `minimum_retained_ms` so settings changes do not reinterpret historical durations. `frame_levels` retains all complete frame levels; the matching boolean array explains which were selected. Older sessions may have no VAD mask and should be interpreted using their original metadata.

VAD masks fit inside the existing `input_info` JSONB column, so this update does not need a new SQL column or RPC parameter. Optional transcripts, measurements, and decisions are saved; raw PCM is never uploaded or written to the pending queue by this implementation.

### Save and retry flow

```mermaid
flowchart LR
    A[Finished practice] --> T[Offline tremor analysis on worker]
    T --> B[Freeze speech and analysis JSON payload]
    B --> C[AtomicFile in private pending_practice directory]
    C --> D[RPC save_vocal_practice_with_tremor]
    D --> E[Transaction: goal, session, attempts, motion results]
    E --> F[Delete local pending file after success]
    D --> G[On failure, keep file for retry]
    G --> D
```

The directory is under `Context.noBackupFilesDir`, and a mutex serializes writes/retries. The same session UUID and payload are reused. The RPC compares a fingerprint on duplicate IDs, so retrying a successfully committed response does not create another session.

Retry requires the same patient account, whether newly signed in or restored from saved tokens. Files are also retried when that patient opens practice again. There is no background worker that promises automatic upload while the app is closed. A new run still needs an online plan load; the local queue covers finalized saves.

Saved Auth sessions and pending result files are the current persistent local storage. Plans/history still come from Supabase, and the account/assignment cache is in memory. There is no persistent offline database cache for previously read plans, profiles, or history.

`PatientDemoFragment` parses Supabase's offset timestamps with `OffsetDateTime.parse(...).atZoneSameInstant(...)`. This accepts returned values such as `2026-11-15T16:49:29.909+00:00` while preserving the recording's local time zone; the earlier `Instant.parse()` path failed on the test handset.

The RPC uses `security invoker` and relies on the caller's RLS permissions. Results are calculated on the phone; the SQL checks ownership, payload consistency, and summary counts. It is not independent verification of the original audio.

## Debug-only validation harness

All implementation lives under `app/src/debug`; the release source set contains no debug activity or launcher. See [Readme.md](Readme.md#debug-only-validation-page) for launch and test instructions. The debug activity is an explicit launcher entry that accepts no external commands or data; microphone capture/export require user actions. It uses the existing application for appearance only and never initializes its lazy Supabase repositories.

| Debug file | Role |
| --- | --- |
| [DebugLabActivity.kt](app/src/debug/java/com/example/final_project/debug/DebugLabActivity.kt) | Separate scrollable test page, runtime microphone permission/rationale/settings handling, system-bar/IME insets, and user-selected file destinations through `CreateDocument`. |
| [DebugLabViewModel.kt](app/src/debug/java/com/example/final_project/debug/DebugLabViewModel.kt) | Serializes test/export operations, retains results/form values across rotation, coordinates existing recorders, and owns temporary raw buffers. No production session state or database operations are used. |
| [DebugAudioAnalysis.kt](app/src/debug/java/com/example/final_project/debug/DebugAudioAnalysis.kt) | Reuses `SpeechMeasurement.frameDbfs`, `SpeechDetector.isSpeech`, and `scoreSpeech`; measures computation with a monotonic nanosecond clock. Reports per-frame processing timings for recorded microphone audio. |
| [DebugWav.kt](app/src/debug/java/com/example/final_project/debug/DebugWav.kt) | Writes recorded mono PCM16 as WAV without normalization or resampling. |
| [SensorRateReport.kt](app/src/debug/java/com/example/final_project/debug/SensorRateReport.kt) | Raw timestamp rate, interval distribution, ordering/finite-value checks, per-second counts, and capture-boundary/internal gaps. It never uses the 100 Hz resampler to claim hardware delivery. |

**Sensor test:** records for exactly 60 monotonic seconds with the same 100 Hz request used in practice. Samples outside the capture interval are excluded. First-to-last Hz is `(N - 1) / sensorSpanSeconds`; whole-capture coverage is `N / captureSeconds`. Passing requires both to be at least **100 Hz**, a completed minute, no invalid/non-increasing samples, and no internal/startup/trailing gap over 100 ms. Every one-second count remains visible. Leaving the foreground or rotating stops the test and marks it incomplete; high rates from a short burst cannot hide missing coverage.

**Audio timing:** `PcmRecorder.capture(keepPcm = true)` records microphone PCM using production source/rate/effect selection. The debug harness then replays complete 20 ms frames through the production DSP functions. Each timer wraps only dBFS calculation plus VAD, after PCM decoding and before collecting results. The first frame is included; VAD creation and final aggregate scoring are measured separately. UI shows median/p95/max and an editable per-frame budget (initially 20 ms), with every frame available in CSV. These numbers do **not** measure microphone buffering, rendering, or end-to-end live feedback latency, and the default budget is not a verified proposal criterion.

**Exports and cleanup:** WAV preserves recorded mono PCM16 without normalization. Sensor CSV contains raw nanosecond timestamp, elapsed seconds, X/Y/Z in m/s² and segment ID. Timing CSV contains frame index/start/end, dBFS, VAD decision and DSP nanoseconds/milliseconds. `CreateDocument` grants access only to the chosen destination; no storage permission or FileProvider is needed. Export/analysis runs off the main thread. Recordings stay in memory until cleared or the ViewModel closes; previously exported files are managed by the user. None are sent to the practice repository or pending-save queue.

Debug unit tests live under `app/src/testDebug`, keeping their references to debug-only types out of release unit tests. `DebugLabRuntimeTest` uses synthetic audio and the native detector on Android, plus a launcher smoke test. Microphone behavior, a full physical-device minute and proposal-specific thresholds still need on-device evaluation.

## Tests and debugging

Production local tests are under `app/src/test/java/com/example/final_project`; debug-only tests are under `app/src/testDebug/java/com/example/final_project/debug`:

- [SpeechMeasurementTest.kt](app/src/test/java/com/example/final_project/SpeechMeasurementTest.kt): synthetic levels, DC offset, soft/strong differences, legacy cutoff scoring, duration, unrounded comparisons, and VAD-mask scoring. The room boundary is calculated from `noiseMarginDb` rather than hardcoded to an older margin. VAD tests check exclusion of non-speech frames, preservation of a soft speech level, and the 200 ms minimum using supplied decisions.
- [PracticeSessionTest.kt](app/src/test/java/com/example/final_project/PracticeSessionTest.kt): distinct phrase counts, legacy contraction matching, and speech-level-only outcomes including the exact target boundary.
- `PracticePlanTest`: dynamic phrase validation and history statistics.
- `TremorAssetTest` and `TremorProcessorTest`: model tensor metadata, JSON contract, exact FFT bands/normalization, anti-alias behavior, timestamps/gaps, centered FIR, trimming and result serialization/thresholds.
- `DebugLabTest`: WAV export header validation, 100 Hz versus 80 Hz, incomplete minutes, sensor boundary stalls and invalid/order checks.

These two files currently declare package `com.example.final_project.audio` even though their directory is the test source root package. The declaration is what determines the test class's fully qualified name. Instrumented tests under `app/src/androidTest` also cover timestamp handling, bundled CPU tremor inference/preprocessing, and the debug lab's native audio path and launcher.

Run `./gradlew :app:assembleDebug :app:testDebugUnitTest` from the root, or use Android Studio. Unit tests supply VAD decisions; they do not execute the native detector or verify saved-session restoration or live Supabase behavior. Build/run success alone does not establish that the unit-test task passed. Check that task's report after running the combined command.

| Symptom | First places to check |
| --- | --- |
| Auth succeeds but login fails | Matching `profiles.id`, uppercase role, readable RLS policy, then `SupabaseUserRepository.authenticate`. |
| Practice plan will not load | Current account UUID, one `practice_plans` row, 1–20 distinct nonblank phrases, matching goal, target range, migrations, and network access. |
| Room check says too noisy | Phone placement/background and `backgroundDbfs + noiseMarginDb` compared with the plan target. Repeat setup in a quieter room. |
| Silence/no usable reading | Microphone permission, device privacy switch, selected input, and retained duration. A `null` level is intentional when insufficient. |
| Meter moves but final level differs | Meter includes recent raw frames; the score is the median of VAD-selected speech frames. |
| Read-aloud unavailable | Installed offline English TTS voice and the fragment's TTS initialization. |
| Words are unchecked | Expected: practice uses speech levels only and saves recognition status `not_run`. |
| Legacy ASR callbacks appear | The recognizer is not called by current practice. Check whether a separate diagnostic or older build is running. |
| Loading fails after locking/leaving with error 42501 for `anon` | Inspect Auth session availability and provider settings. A publishable key in the Authorization header means no user token was attached; restore the signed-in session rather than granting anonymous access to patient records. |
| History timestamp parse error at `+00:00` | Use the current `OffsetDateTime` path and inspect `PracticeProgress`. A valid offset timestamp does not require a SQL data rewrite. |
| Saved-account opening fails | Check profile access, connectivity, and Auth session state; the startup restore has a 15-second timeout and a retry dialog. |
| A build reports `Unable to strip ... libvad_jni.so` | This packaging warning alone is not a failed VAD test. Check the actual failed task and verify native loading/detection separately on the handset. |
| Recording restarts unexpectedly | Capture `operation` token and fragment narration generation/utterance ID; verify lifecycle pause is reached. |
| Save fails | RPC name/`p_session` parameter, attempt columns, RLS/grants, matching account, and pending-file payload. |
| “Session ID already exists with different data” | A retry used different data for the same UUID. Keep a finalized payload fixed; investigate rather than generating duplicates. |
| Dashboard totals do not change | Save acknowledgement, `practice_daily_progress` visibility, stored local practice date, and duplicate phrase text. |
| Clinician charts or motion results do not update | Refresh the selected patient's saved sessions; verify the motion migration and successful session upload. Feedback notes still use demo content. |
| Tremor result says Insufficient data | Both JSON assets and model must be present; each continuous stretch needs enough data for two five-second edge trims plus a complete five-second window. Check sensor availability, pauses, gaps, and analysis reason. |
| Motion results fail to load/save | Apply `202611180001_tremor_analysis.sql`; verify RLS access and `save_vocal_practice_with_tremor`. A network/schema error is not a negative tremor result. |
| Assignment changes do not appear | Refresh the profile cache through another sign-in or cold-start restoration. Ordinary background/foreground transitions keep the in-memory profile. |
| Gradle cannot find the requested Java version | Gradle daemon/toolchain settings and `gradle-daemon-jvm.properties`; source Java 11 is a separate setting. |

For logs, filter by these app-specific tags:

| Tag | What it tells you |
| --- | --- |
| `PracticeProgress` | Which read started: sessions, daily progress, plan, or parsing; exceptions include the actual failed refresh. |
| `PracticeAudio` | Requested source, sample rate, and routed input type after capture starts. Source `6` is `VOICE_RECOGNITION`; input type `15` is a built-in microphone. These settings alone do not prove absence of device processing. |
| `TremorAnalysis` | Offline preprocessing/runtime failures; raw acceleration is not logged. |
| `DebugLabTiming` | Debug-only audio benchmark summary and recorder settings; per-frame timings are exported separately as CSV. |
| `PracticeASR` | Legacy recognizer diagnostics only; not emitted by current practice. Preconditions, installed models, pipe-write status, result/segment counts, transcript character count, provider errors, timeout, and cancellation. Transcript contents are not printed by these diagnostic statements. |

On the handset, check saved sign-in after closing/reopening, explicit logout, lock/unlock, comfortable/soft/silent recordings, non-speech sounds, read-aloud while paused, return to Home after saving, immediate level-based retry/continue, and pending-save retry after disconnecting the network.

When changing code, keep DSP in `audio`, session transitions in the ViewModel, Android UI/TTS handling in the fragment, and database mapping in the repository. Keep raw capture and optional narration separate so prompt audio cannot affect a level result.

## Database setup

The app does not run schema migrations automatically. This section is reference SQL for rebuilding the backend in a **new Supabase project**; it is not an automatically applied migration or a live-database verification.

The saved-login, timestamp, navigation, and VAD updates use the existing schema below. The later tremor feature additionally requires `202611180001_tremor_analysis.sql` after the two clinician migrations. VAD settings and per-attempt masks are stored in `practice_sessions.input_info`, so an already configured backend does not need these creation statements rerun for the recent Android changes.

If your existing project already has these objects, keep it and compare the contract above rather than rerunning `CREATE TABLE` statements. Existing schemas need a reviewed migration for their current state. Run each SQL block separately in the Supabase SQL Editor, in the order below; failed transactions must be resolved before continuing.

### 1. Create the account and base session tables

These tables must exist before the practice-feature migration. Profile roles/assignments are provisioned in the dashboard/SQL Editor; the Android client can only update its own onboarding flag.

```sql
begin;

create table public.profiles (
    id uuid primary key references auth.users(id) on delete cascade,
    name text not null,
    role text not null check (role in ('PATIENT', 'CLINICIAN')),
    assigned_clinician_id uuid references public.profiles(id),
    first_login boolean not null default false,
    created_at timestamptz not null default now(),
    check (
        assigned_clinician_id is null or
        (role = 'PATIENT' and assigned_clinician_id <> id)
    )
);

create index profiles_assigned_clinician_idx
    on public.profiles(assigned_clinician_id);

-- The practice migration below adds the newer session fields to this table.
create table public.practice_sessions (
    id uuid primary key default gen_random_uuid(),
    patient_id uuid not null references public.profiles(id),
    started_at timestamptz not null default now(),
    practiced_phrases integer not null check (practiced_phrases between 0 and 5),
    duration_seconds integer not null check (duration_seconds >= 0),
    mean_voice_level_dbfs double precision,
    speaking_time_meeting_target_percent integer
        check (speaking_time_meeting_target_percent between 0 and 100)
);

alter table public.profiles enable row level security;
alter table public.practice_sessions enable row level security;

revoke all on public.profiles, public.practice_sessions from anon, authenticated;
grant usage on schema public to authenticated;
grant select on public.profiles to authenticated;
grant update (first_login) on public.profiles to authenticated;
grant select, insert on public.practice_sessions to authenticated;

-- Accounts see themselves and, for clinicians, their assigned patients.
create policy profiles_read on public.profiles
for select to authenticated
using (
    id = (select auth.uid()) or
    assigned_clinician_id = (select auth.uid())
);

-- The app can clear its own onboarding flag, but cannot edit roles or assignments.
create policy profiles_onboarding_update on public.profiles
for update to authenticated
using (id = (select auth.uid()))
with check (id = (select auth.uid()));

create policy practice_sessions_read on public.practice_sessions
for select to authenticated
using (
    patient_id = (select auth.uid()) or exists (
        select 1 from public.profiles p
        where p.id = patient_id
          and p.assigned_clinician_id = (select auth.uid())
    )
);

create policy practice_sessions_insert on public.practice_sessions
for insert to authenticated
with check (
    patient_id = (select auth.uid()) and exists (
        select 1 from public.profiles p
        where p.id = patient_id and p.role = 'PATIENT'
    )
);

commit;

```

### 2. Create the practice objects

This migration adds the current plan/goal/attempt schema, session fields, policies, RPC, and daily-progress view. It seeds a plan for any patient profiles already present. The base-table policies and grants in step 1 are also required.

```sql
begin;

create table public.practice_plans (
    patient_id uuid primary key references public.profiles(id),
    target_dbfs double precision not null default -30 check (target_dbfs between -120 and 0),
    daily_phrase_goal integer not null default 5 check (daily_phrase_goal = 5),
    phrases text[] not null default array[
        'Good morning. It is nice to see you.',
        'I would like a glass of water.',
        'Please give me a moment.',
        'I am ready to start my day.',
        'Thank you for spending time with me.'
    ] check (cardinality(phrases) = 5 and array_position(phrases, null) is null),
    updated_at timestamptz not null default now()
);

create table public.practice_daily_goals (
    patient_id uuid not null references public.profiles(id),
    practice_date date not null,
    zone_id text not null,
    target_phrase_count integer not null check (target_phrase_count = 5),
    primary key (patient_id, practice_date)
);

alter table public.practice_sessions
    add column practice_date date,
    add column zone_id text,
    add column ended_at timestamptz,
    add column target_dbfs double precision check (target_dbfs between -120 and 0),
    add column targets_met integer check (targets_met between 0 and 5),
    add column session_status text check (session_status in ('completed', 'ended_early')),
    add column background_dbfs double precision,
    add column cutoff_dbfs double precision,
    add column input_info jsonb,
    add column plan_phrases text[],
    add column payload_fingerprint text;

create table public.practice_attempts (
    id uuid primary key,
    session_id uuid not null references public.practice_sessions(id),
    patient_id uuid not null references public.profiles(id),
    phrase_index integer not null check (phrase_index between 1 and 5),
    phrase text not null,
    attempt_number integer not null check (attempt_number between 1 and 3),
    recorded_at timestamptz not null,
    level_dbfs double precision check (level_dbfs between -120 and 0),
    target_dbfs double precision not null check (target_dbfs between -120 and 0),
    retained_ms integer not null check (retained_ms >= 0),
    frame_ms integer not null check (frame_ms between 1 and 100),
    minimum_retained_ms integer not null check (minimum_retained_ms between 1 and 2000),
    total_frames integer not null check (total_frames between 0 and 120000),
    retained_frames integer not null check (retained_frames between 0 and total_frames),
    frames_meeting_target integer not null check (frames_meeting_target between 0 and retained_frames),
    retained_level_sum double precision not null,
    frame_levels jsonb not null check (jsonb_typeof(frame_levels) = 'array'),
    transcript text,
    words_match boolean,
    recognition_status text not null check (
        recognition_status in ('checked', 'unavailable', 'timeout', 'not_run')
    ),
    outcome text not null check (
        outcome in ('no_reading', 'below_target', 'words_missing', 'target_reached')
    ),
    unique (session_id, phrase_index, attempt_number),
    check ((level_dbfs is null and retained_ms < minimum_retained_ms)
        or (level_dbfs is not null and retained_ms >= minimum_retained_ms))
);

create index practice_attempts_patient_date_idx
    on public.practice_attempts(patient_id, recorded_at);
create index practice_sessions_patient_day_idx
    on public.practice_sessions(patient_id, practice_date);

alter table public.practice_plans enable row level security;
alter table public.practice_daily_goals enable row level security;
alter table public.practice_attempts enable row level security;

revoke all on public.practice_plans, public.practice_daily_goals,
    public.practice_attempts from anon, authenticated;
grant select, insert, update on public.practice_plans to authenticated;
grant select, insert on public.practice_daily_goals, public.practice_attempts to authenticated;

create policy practice_plans_read on public.practice_plans for select to authenticated
using (patient_id = (select auth.uid()) or exists (
    select 1 from public.profiles p
    where p.id = patient_id and p.assigned_clinician_id = (select auth.uid())
));

create policy practice_plans_clinician_insert on public.practice_plans
for insert to authenticated with check (exists (
    select 1 from public.profiles p
    join public.profiles clinician on clinician.id = (select auth.uid())
    where p.id = patient_id and p.role = 'PATIENT'
      and p.assigned_clinician_id = clinician.id and clinician.role = 'CLINICIAN'
));

create policy practice_plans_clinician_update on public.practice_plans
for update to authenticated
using (exists (
    select 1 from public.profiles p
    join public.profiles clinician on clinician.id = (select auth.uid())
    where p.id = patient_id and p.assigned_clinician_id = clinician.id
      and clinician.role = 'CLINICIAN'
))
with check (exists (
    select 1 from public.profiles p
    join public.profiles clinician on clinician.id = (select auth.uid())
    where p.id = patient_id and p.role = 'PATIENT'
      and p.assigned_clinician_id = clinician.id and clinician.role = 'CLINICIAN'
));

create policy practice_daily_goals_read on public.practice_daily_goals
for select to authenticated
using (patient_id = (select auth.uid()) or exists (
    select 1 from public.profiles p
    where p.id = patient_id and p.assigned_clinician_id = (select auth.uid())
));

create policy practice_daily_goals_insert on public.practice_daily_goals
for insert to authenticated
with check (patient_id = (select auth.uid()) and exists (
    select 1 from public.profiles p where p.id = patient_id and p.role = 'PATIENT'
));

create policy practice_attempts_read on public.practice_attempts
for select to authenticated
using (patient_id = (select auth.uid()) or exists (
    select 1 from public.profiles p
    where p.id = patient_id and p.assigned_clinician_id = (select auth.uid())
));

create policy practice_attempts_insert on public.practice_attempts
for insert to authenticated with check (
    patient_id = (select auth.uid()) and exists (
        select 1 from public.practice_sessions s
        where s.id = session_id and s.patient_id = (select auth.uid())
    ) and exists (
        select 1 from public.profiles p where p.id = patient_id and p.role = 'PATIENT'
    )
);

-- One transaction saves the day goal, session and all finalized attempts.
-- The stable UUID and payload fingerprint make a network retry idempotent.
create function public.save_vocal_practice(p_session jsonb)
returns uuid language plpgsql security invoker set search_path = '' as $$
declare
    sid uuid := (p_session->>'id')::uuid;
    uid uuid := auth.uid();
    a jsonb;
    existing_hash text;
    fingerprint text := pg_catalog.md5(p_session::text);
    phrases text[];
begin
    if uid is null or (p_session->>'patient_id')::uuid <> uid
       or not exists (select 1 from public.profiles where id = uid and role = 'PATIENT') then
        raise exception 'A patient may only save their own practice';
    end if;

    perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended(sid::text, 0));

    select payload_fingerprint into existing_hash
    from public.practice_sessions where id = sid and patient_id = uid;
    if found then
        if existing_hash is distinct from fingerprint then
            raise exception 'Session ID already exists with different data';
        end if;
        return sid;
    end if;

    if jsonb_typeof(p_session->'attempts') <> 'array'
       or jsonb_array_length(p_session->'attempts') > 15
       or jsonb_array_length(p_session->'phrases') <> 5
       or (p_session->>'daily_goal')::integer <> 5 then
        raise exception 'Invalid practice payload';
    end if;
    phrases := array(select jsonb_array_elements_text(p_session->'phrases'));

    insert into public.practice_daily_goals (
        patient_id, practice_date, zone_id, target_phrase_count
    ) values (
        uid, (p_session->>'practice_date')::date, p_session->>'zone_id', 5
    ) on conflict (patient_id, practice_date) do nothing;

    insert into public.practice_sessions (
        id, patient_id, started_at, ended_at, duration_seconds,
        practiced_phrases, mean_voice_level_dbfs, speaking_time_meeting_target_percent,
        practice_date, zone_id, target_dbfs, targets_met, session_status,
        background_dbfs, cutoff_dbfs, input_info, plan_phrases, payload_fingerprint
    ) values (
        sid, uid, (p_session->>'started_at')::timestamptz,
        (p_session->>'ended_at')::timestamptz,
        (p_session->>'duration_seconds')::integer,
        (p_session->>'practiced_phrases')::integer,
        (p_session->>'mean_voice_level_dbfs')::double precision,
        (p_session->>'speaking_time_meeting_target_percent')::integer,
        (p_session->>'practice_date')::date, p_session->>'zone_id',
        (p_session->>'target_dbfs')::double precision,
        (p_session->>'targets_met')::integer, p_session->>'session_status',
        (p_session->>'background_dbfs')::double precision,
        (p_session->>'cutoff_dbfs')::double precision,
        p_session->'input_info', phrases, fingerprint
    );

    for a in select value from jsonb_array_elements(p_session->'attempts') loop
        if a->>'phrase' is distinct from phrases[(a->>'phrase_index')::integer]
           or (a->>'target_dbfs')::double precision <> (p_session->>'target_dbfs')::double precision
           or jsonb_array_length(a->'frame_levels') <> (a->>'total_frames')::integer
           or (a->>'retained_ms')::integer <> (a->>'retained_frames')::integer * (a->>'frame_ms')::integer then
            raise exception 'Invalid attempt snapshot';
        end if;
        insert into public.practice_attempts (
            id, session_id, patient_id, phrase_index, phrase, attempt_number,
            recorded_at, level_dbfs, target_dbfs, retained_ms, frame_ms, minimum_retained_ms, total_frames,
            retained_frames, frames_meeting_target, retained_level_sum, frame_levels,
            transcript, words_match, recognition_status, outcome
        ) values (
            (a->>'id')::uuid, sid, uid, (a->>'phrase_index')::integer,
            a->>'phrase', (a->>'attempt_number')::integer,
            (a->>'recorded_at')::timestamptz, (a->>'level_dbfs')::double precision,
            (a->>'target_dbfs')::double precision, (a->>'retained_ms')::integer,
            (a->>'frame_ms')::integer, (a->>'minimum_retained_ms')::integer,
            (a->>'total_frames')::integer, (a->>'retained_frames')::integer,
            (a->>'frames_meeting_target')::integer,
            (a->>'retained_level_sum')::double precision, a->'frame_levels',
            a->>'transcript', (a->>'words_match')::boolean,
            a->>'recognition_status', a->>'outcome'
        );
    end loop;

    -- Validate summary counts without moving signal processing off the phone.
    if (select count(distinct phrase_index) from public.practice_attempts
        where session_id = sid and level_dbfs is not null) <>
            (p_session->>'practiced_phrases')::integer
       or (select count(distinct phrase_index) from public.practice_attempts
        where session_id = sid and level_dbfs >= target_dbfs) <>
            (p_session->>'targets_met')::integer then
        raise exception 'Summary does not match attempts';
    end if;
    return sid;
end;
$$;

revoke all on function public.save_vocal_practice(jsonb) from public, anon;
grant execute on function public.save_vocal_practice(jsonb) to authenticated;

create view public.practice_daily_progress with (security_invoker = true) as
select g.patient_id, g.practice_date, g.target_phrase_count,
       least(g.target_phrase_count, count(distinct a.phrase)
           filter (where a.level_dbfs is not null)::integer) as practiced_phrases,
       least(g.target_phrase_count, count(distinct a.phrase)
           filter (where a.level_dbfs >= a.target_dbfs)::integer) as targets_met
from public.practice_daily_goals g
left join public.practice_sessions s
    on s.patient_id = g.patient_id and s.practice_date = g.practice_date
left join public.practice_attempts a on a.session_id = s.id
group by g.patient_id, g.practice_date, g.target_phrase_count;
grant select on public.practice_daily_progress to authenticated;

-- Seed the five demo phrases and editable -30 dBFS target for existing patients.
insert into public.practice_plans (patient_id)
select id from public.profiles where role = 'PATIENT'
on conflict (patient_id) do nothing;

commit;

-- Before the presentation, edit target_dbfs in practice_plans for your demo patient.
-- The app snapshots that target for each session and never changes it during setup.

```

### 3. Create Auth accounts and matching profiles

In Supabase Authentication, create the demo clinician and patient email/password users and ensure their emails are confirmed. Copy their Auth UUIDs. The following placeholders must be replaced with those UUIDs before running the SQL.

Passwords stay in Supabase Auth. They do not belong in `profiles` or `users.json`.

```sql
-- Insert the clinician first because the patient row references it.
insert into public.profiles (id, name, role, first_login)
values (
    '<CLINICIAN_AUTH_UUID>'::uuid,
    'Demo Clinician',
    'CLINICIAN',
    false
);

insert into public.profiles (
    id, name, role, assigned_clinician_id, first_login
)
values (
    '<PATIENT_AUTH_UUID>'::uuid,
    'Demo Patient',
    'PATIENT',
    '<CLINICIAN_AUTH_UUID>'::uuid,
    false
);

-- Also seed newly created patients, since step 2 may have run before their profiles.
insert into public.practice_plans (patient_id)
select id from public.profiles where role = 'PATIENT'
on conflict (patient_id) do nothing;
```

Use `first_login = true` when you want the app to ask an account to replace its temporary password. Use `false` when you have already chosen the intended demo password.

### 4. Check the demo plan and client configuration

The default plan contains:

1. Good morning. It is nice to see you.
2. I would like a glass of water.
3. Please give me a moment.
4. I am ready to start my day.
5. Thank you for spending time with me.

Before the presentation, use comfortable readings on the actual handset to select the demo patient's target. This query sets the starting value; replace the UUID and adjust the level after testing.

```sql
update public.practice_plans
set target_dbfs = -30.0, updated_at = now()
where patient_id = '<PATIENT_AUTH_UUID>'::uuid;

select patient_id, target_dbfs, daily_phrase_goal, phrases
from public.practice_plans
where patient_id = '<PATIENT_AUTH_UUID>'::uuid;
```

Set the matching project URL and publishable key in [SupabaseProvider.kt](app/src/main/java/com/example/final_project/data/remote/SupabaseProvider.kt). Keep administrative keys out of the app. This guide deliberately contains no real account credentials or project keys.

Sign in on the handset, load the plan, complete setup, record a comfortable phrase, retry softly, and try silence. Finish the session and confirm **Practice saved.** Then inspect `practice_sessions` and its related `practice_attempts` rows in the dashboard. Silence should have a NULL level, and retries should retain their individual attempt numbers while daily counts avoid duplicates.

SQL Editor normally uses an administrative database role. Its successful queries alone do not verify what a signed-in Android patient/clinician can access; test those account flows with the app's publishable-key client.
