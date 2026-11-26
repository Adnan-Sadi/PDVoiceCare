# PDVoiceCare

PDVoiceCare is an Android final-project app for guided vocal practice for people with Parkinson's disease. Patients read short everyday phrases and receive feedback about their recorded speaking level.

Levels are measured on the phone in **dBFS**, relative to digital full scale. The app compares each usable attempt with the target saved in that patient's practice plan.

## Features currently implemented

- Supabase email/password sign-in, saved-session restoration after app restarts, and patient/clinician account roles.
- First-login password changes for accounts marked `first_login`.
- Role-based navigation and account appearance settings: light, dark, or system theme.
- Clinician-editable Supabase plans with 1–20 distinct phrases, a matching daily goal, and an individual speaking target.
- A two-second quiet-room check before practice; no sample phrase or automatic target calibration.
- Mono PCM16 recording with `AudioRecord`, offline WebRTC voice activity detection (VAD), and the same measurement path for setup and practice.
- Unrounded median dBFS scoring over detected speech frames, with at least 200 ms of speech required.
- Large phrase text, text-size controls, a live speaking meter, and optional device read-aloud, including while practice is paused.
- Speech-level-only success and retry feedback; ASR is not run during practice.
- Two retries per phrase, Continue, Pause/Resume, and End practice.
- Automatic recording cancellation when the practice screen pauses or leaves the foreground.
- Session summaries, saved attempt results, daily totals, patient history/calendar views, and a direct return to Home.
- Private pending-save files that can be retried after an upload fails.
- Offline accelerometer-based tremor classification after vocal practice, using the bundled LiteRT model.
- Clinician motion summaries, positive-window counts, and a session-time classification chart that leaves excluded intervals blank.

Clinician overviews, session history, phrase attempts, charts, and plan editing use Supabase. Both roles can see the average of the latest seven valid session means. Add patient uses the authenticated `create-patient` Edge Function and the existing first-login password-change flow. Tremor results use the recorded session's offline analysis. Clinician-feedback notes remain demonstration content.

## Requirements

- Android Studio compatible with the project's Android Gradle Plugin `9.5.0`. The root build config selects Kotlin `2.4.0` to match bundled LiteRT `2.3.0` metadata.
- Android SDK Platform `37`; the app's minimum Android version is API `24`.
- A configured Gradle JDK. The repository's `gradle/gradle-daemon-jvm.properties` requests Java `25` for the Gradle daemon. Java source compatibility is set separately to Java `11`.
- Internet access for dependency downloads, Supabase sign-in/session refresh, profile and plan loading, history refresh, and cloud saves. Saved sign-in does not provide an offline database cache.
- A provisioned Supabase project with the schema, policies, view, and RPC described in [the database setup guide](CodebaseGuide.md#database-setup).
- A physical Android handset with a microphone and accelerometer for recording and hardware-rate testing.

Practice does not require an ASR service or a downloaded speech-recognition model. Read-aloud requires an installed offline English TTS voice.

## Set up and run

1. Clone the repository, then open its root folder in Android Studio.
2. Install SDK Platform 37 and let Gradle sync. The WebRTC VAD dependency is downloaded from the JitPack repository configured in `settings.gradle.kts`. Check the Gradle JDK settings if Java/toolchain resolution fails.
3. Prepare the Supabase backend. The [codebase guide](CodebaseGuide.md#database-setup) contains reference SQL for a new project and instructions for creating account profiles and practice plans.
4. Open [SupabaseProvider.kt](app/src/main/java/com/example/final_project/data/remote/SupabaseProvider.kt). Set `supabaseUrl` and `supabaseKey` to your project's URL and **publishable** key. Use a publishable key in the app; administrative/secret keys belong outside the Android client.
5. Create confirmed email/password accounts in Supabase Authentication and matching `profiles` rows. Roles must be `PATIENT` or `CLINICIAN`. Assign each patient to the appropriate clinician UUID and create their `practice_plans` row.
6. Connect your handset with USB debugging enabled, select the `app` run configuration, and run the app.
7. Sign in as a patient, choose **Start practice**, and allow microphone access when requested.

Supabase saves session tokens locally; the entered password is not saved by this implementation. After a process restart, the login screen restores the session and reloads the account profile before routing to the appropriate screen. Opening the saved account has a 15-second timeout with retry/login options. Explicit logout clears the saved session. Reauthentication is needed if the session is no longer valid.

Practice plans and history still load from Supabase. Finalized sessions awaiting upload are stored privately on the phone, but previously loaded history/plans do not yet have a persistent offline cache.

### Enable the clinician features

For an existing database, run these files in the Supabase SQL Editor, in order:

1. [Dynamic clinician plans migration](supabase/migrations/202611150001_dynamic_clinician.sql).
2. [Server-only patient provisioning migration](supabase/migrations/202611150002_patient_provisioning.sql).
3. [Offline tremor analysis migration](supabase/migrations/202611180001_tremor_analysis.sql).

For a new project, first create the baseline schema from CodebaseGuide.md, then apply these migrations. Existing five-phrase plans and queued session payloads remain supported.

Deploy [create-patient](supabase/functions/create-patient/index.ts) to the **same project** configured in the Android app, using the Supabase dashboard or `supabase functions deploy create-patient --project-ref YOUR_PROJECT_REF`. Keep JWT verification enabled. The handler also verifies the token with Auth and checks the clinician role. Hosted Functions normally supply `SUPABASE_URL` and `SUPABASE_SERVICE_ROLE_KEY`; these are server secrets and must never be added to the Android client.

Sign in as a clinician to edit an assigned patient's existing phrases and target. Plan saves detect conflicting edits. Changes apply to the next session; a day's quota stays at the count recorded by its first saved session. Session details preserve their original phrase count and target. New patients start with the existing five phrases and the target entered by their clinician.

Clinician provisioning issues a confirmed login with a temporary password (12–128 characters) and requires a password change on first login; it does not independently verify email ownership. Passwords are not saved in screen state or logs. Retry an interrupted creation with the same details. Existing unrelated email accounts are never reassigned.

The SQL and Edge Function must be deployed before their corresponding Android features can work. Local build/tests do not verify live database policies, account creation, or email delivery.

### Run a practice session

1. Choose a quiet room and hold the phone near your mouth as you would on a speakerphone call.
2. Start the microphone check. Stay quiet for its two-second countdown.
3. After **Room check complete**, tap **Begin practice**.
4. Read each phrase, then tap **I'm done**. During an active attempt, **Hear phrase** discards the unfinished recording and starts a fresh recording after narration.
5. Use **Pause** to stop recording. **Hear phrase** remains available while paused and on the result screen; it leaves the microphone stopped. Tap **Resume** to continue a paused attempt.
6. Retry or continue through the assigned phrases, then finish and review the summary. **Back to Home** becomes available after the save attempt finishes.

A phrase counts as practiced when it has a usable reading. It succeeds when its unrounded median speech level meets or exceeds the assigned target. A missing or below-target reading allows a retry, up to the existing attempt limit. Recognized words do not affect results, and there is no clarity feedback or ASR wait. Retries do not count as extra phrases. The room check does not contribute to the daily goal or change the assigned target.

The room check uses the median quiet level plus a 10 dB suitability margin; that reference must stay below the assigned target. During practice attempts, VAD selects speech frames rather than applying that margin as a volume gate. The app then measures those frames without normalization. The −30 dBFS demo target is an editable starting value: use three comfortable readings on the actual handset with consistent placement before choosing the demo target.

If saving fails, keep the summary open and use **Retry save**. Pending files on this phone are also retried when practice is opened again for the same account. A successful cloud save is shown as **Practice saved.**

## Offline tremor analysis

Motion recording begins at **Begin practice**, after microphone setup. The app requests raw `TYPE_ACCELEROMETER` samples at 100 Hz, preserving X/Y/Z in m/s² and sensor timestamps. Actual delivery is device-dependent. Pauses and gaps over 0.1 seconds split the recording into separate continuous stretches.

After practice, a background worker resamples onto an exact 100 Hz timeline, applies anti-alias filtering when downsampling, and applies the exported 513-tap centered high-pass FIR independently to each axis. It excludes five seconds at each end of each stretch and analyzes only complete, nonoverlapping five-second windows. Short stretches may therefore show **Insufficient data**.

Each window produces nine overlapping FFT feature frames, standardized with the exported statistics, for the bundled CPU LiteRT model. Its output already includes sigmoid; scores are used unchanged. The experimental positive threshold is `score >= 0.5`. This threshold has not been validated against individually annotated tremor windows.

**Keep all three files in `app/src/main/assets`:**

- `tremor_gru.tflite`: the trained model.
- `tremor_preprocessing.json`: feature order, means, standard deviations, and model input settings.
- `phone_preprocessing_settings.json`: exported filter coefficients, trimming/window settings, and threshold.

The model alone is insufficient: both JSON files are loaded at runtime. Only analysis status and each window's session-relative start/end time, score, and classification are saved; raw acceleration stays in memory and is discarded. The existing pending-save queue saves speech and motion results together through `save_vocal_practice_with_tremor`. Older queued sessions still use the original speech RPC.

The clinician overview shows the latest session's result; session details show the selected session's result. Any positive window produces **Possible tremor detected**; otherwise analyzed windows produce **No tremor detected in analyzed data.** The step chart highlights positive intervals and leaves trimmed edges, gaps, pauses, and incomplete windows blank. Its elapsed timeline includes pauses, unlike the session's active-practice duration. Missing or unusable recordings show **Insufficient data**, and load failures are shown separately.

## Debug-only validation page

Select the **debug** build variant in Android Studio and install/run the app. Open the additional **PDVoiceCare Debug Lab** launcher icon on the handset. Alternatively, create an Android App run configuration for module `app`, choose **Specified Activity**, and enter `com.example.final_project.debug.DebugLabActivity`.

The lab's activity, manifest entry, and helpers live entirely under `app/src/debug` and are excluded from release APKs. It reuses the production audio/accelerometer code and does not obtain a repository, sign in, or contact Supabase. For timing measurements, use **Run** without an attached debugger; breakpoints and debugger overhead can distort results. Android Studio's **Debug** action is still available when investigating code.

| Test | How to use it | What is measured |
| --- | --- | --- |
| Sensor rate | Tap **Record accelerometer for 60 seconds** and keep the page visible. | Raw sensor timestamps: first-to-last mean Hz, samples divided by capture duration, interval median/p95/max, gaps over 100 ms, invalid/order errors, and every one-second count. The requirement is now **100 Hz**, not 80 Hz; the production recorder requests 100 Hz. |
| Audio computation | Tap **Record microphone and benchmark**, speak a few phrases, and tap **Stop** (30-second maximum). | After capture, replays each 20 ms frame through the existing dBFS and VAD functions. Reports median/p95/max computation time, frames over the editable budget, VAD initialization time, and final scoring time. |

The sensor test checks average rate and continuity separately; a good average does not establish perfectly uniform sampling. Early stop, backgrounding, or rotation marks the one-minute test incomplete. No interpolation or model output is used to claim a sensor rate.

The audio timing test is a **DSP replay benchmark**, not a measurement of microphone-to-screen feedback latency. It excludes microphone waiting, PCM decoding, UI work, and file export; the first processed frame is included. The initial 20 ms budget is the audio frame duration, not an asserted proposal acceptance threshold. Set the budget to the value required by your evaluation plan.

Separate export buttons save the microphone recording as **WAV**, raw acceleration as **CSV**, every audio frame's timing as **CSV**. Android's file picker lets you choose Downloads or another destination without broad storage permission. Raw recordings remain only in memory until exported; **Clear recordings and results from memory** removes the in-memory copies, and closing the lab releases them. Already exported files remain where you saved them. Nothing from this page is queued or uploaded to Supabase.

## Build and tests

From the project root, with Java configured for the terminal:

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

On Windows, use `gradlew.bat`. You can also build and run the test classes through Android Studio.

Unit tests cover RMS, constant-offset removal, amplitude differences, the configured room-check boundary, minimum usable duration, unrounded scoring, VAD-based frame selection from supplied decisions, legacy word-matching helpers, speech-level-only outcomes, and phrase summary counts. Older level-gate scoring tests remain as reference coverage. Tremor tests additionally cover the bundled model's input/output metadata, exported settings, timestamp resampling, anti-alias filtering, gap splitting, trimming, FFT band endpoints, normalization, and threshold boundaries. `TremorRuntimeTest` runs the bundled CPU model and full preprocessing pipeline on an Android device; these checks do not establish clinical accuracy.

Debug-only unit tests under `src/testDebug` cover WAV export and raw sensor-rate statistics. `DebugLabRuntimeTest` exercises native VAD/dBFS timing on synthetic audio and opens the isolated debug page. Local scoring tests do not run the native VAD model or validate microphone input, session restoration, or live Supabase saves. Use the handset checks below for those paths.

## Handset checks

| Check | Expected behavior |
| --- | --- |
| Comfortable phrase | A usable level is shown and compared with the saved target. |
| Soft but measurable phrase | A lower level is shown; below-target feedback asks for a little more volume if comfortable. |
| Silence, then I'm done | The attempt has no usable reading; the saved level is NULL. |
| Hear phrase during an active attempt | A fresh recording starts after read-aloud finishes. |
| Hear phrase while paused or viewing a result | Narration plays while the microphone stays stopped. |
| Speech-level-only results | At/above target succeeds immediately; missing/below-target readings allow retry. No word-check or clarity prompt appears. |
| Close/reopen the app, then explicitly log out | A valid saved session restores on reopen; logout prevents restoration. |
| Back to Home after finishing | The summary is removed from the active back stack and Home is shown. |
| Pause, rotate, lock the phone, or leave the app | Recording stops and unfinished audio is discarded. |
| Disconnect the network after loading a plan, then finish | Saving can be retried without creating a duplicate session. |

## Codebase guide

See [CodebaseGuide.md](CodebaseGuide.md) for the file map, screen/data flow, measurement details, backend contract, and debugging notes.

## License

See [LICENSE](LICENSE) for the Apache License 2.0 terms.
