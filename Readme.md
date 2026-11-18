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
- Optional on-device word checking using the completed recording and segmented recognition callbacks when the installed recognizer supports them.
- Two retries per phrase, Continue, Pause/Resume, and End practice.
- Automatic recording cancellation when the practice screen pauses or leaves the foreground.
- Session summaries, saved attempt results, daily totals, patient history/calendar views, and a direct return to Home.
- Private pending-save files that can be retried after an upload fails.

Clinician overviews, session history, phrase attempts, charts, and plan editing use Supabase. Both roles can see the average of the latest seven valid session means. Add patient uses the authenticated `create-patient` Edge Function and the existing first-login password-change flow. Tremor results and clinician-feedback notes remain demonstration content.

## Requirements

- Android Studio compatible with the project's Android Gradle Plugin `9.5.0`.
- Android SDK Platform `37`; the app's minimum Android version is API `24`.
- A configured Gradle JDK. The repository's `gradle/gradle-daemon-jvm.properties` requests Java `25` for the Gradle daemon. Java source compatibility is set separately to Java `11`.
- Internet access for dependency downloads, Supabase sign-in/session refresh, profile and plan loading, history refresh, and cloud saves. Saved sign-in does not provide an offline database cache.
- A provisioned Supabase project with the schema, policies, view, and RPC described in [the database setup guide](CodebaseGuide.md#database-setup).
- A physical Android handset for microphone testing.

Word checking requires Android 13/API 33 or newer, an installed on-device English model, and a service that accepts recorded PCM and the requested recognition mode. An installed model alone does not establish compatibility. Successful recorded-audio transcription still needs verification on the demo handset; unavailable or timed-out checking does not count as incorrect words. Read-aloud requires an installed offline English TTS voice.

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

A phrase counts as practiced when it has a usable reading. Retries do not count as extra phrases. The room check does not contribute to the daily goal or change the assigned target.

The room check uses the median quiet level plus a 10 dB suitability margin; that reference must stay below the assigned target. During practice attempts, VAD selects speech frames rather than applying that margin as a volume gate. The app then measures those frames without normalization. The −30 dBFS demo target is an editable starting value: use three comfortable readings on the actual handset with consistent placement before choosing the demo target.

If saving fails, keep the summary open and use **Retry save**. Pending files on this phone are also retried when practice is opened again for the same account. A successful cloud save is shown as **Practice saved.**

## Build and tests

From the project root, with Java configured for the terminal:

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

On Windows, use `gradlew.bat`. You can also build and run the test classes through Android Studio.

Unit tests cover RMS, constant-offset removal, amplitude differences, the configured room-check boundary, minimum usable duration, unrounded scoring, VAD-based frame selection from supplied decisions, word matching, feedback priority, and phrase summary counts. Older level-gate scoring tests remain as reference coverage. The existing instrumented test can be run on a device with `:app:connectedDebugAndroidTest`; it currently checks the app context.

Local scoring tests do not run the native VAD model or validate microphone input, recorded-audio ASR, session restoration, or live Supabase saves. Use the handset checks below for those paths.

## Handset checks

| Check | Expected behavior |
| --- | --- |
| Comfortable phrase | A usable level is shown and compared with the saved target. |
| Soft but measurable phrase | A lower level is shown; below-target feedback asks for a little more volume if comfortable. |
| Silence, then I'm done | The attempt has no usable reading; the saved level is NULL. |
| Hear phrase during an active attempt | A fresh recording starts after read-aloud finishes. |
| Hear phrase while paused or viewing a result | Narration plays while the microphone stays stopped. |
| Word checking | A compatible provider returns text/segments and the words are checked; otherwise the level result remains usable. |
| Close/reopen the app, then explicitly log out | A valid saved session restores on reopen; logout prevents restoration. |
| Back to Home after finishing | The summary is removed from the active back stack and Home is shown. |
| Pause, rotate, lock the phone, or leave the app | Recording stops and unfinished audio is discarded. |
| Disconnect the network after loading a plan, then finish | Saving can be retried without creating a duplicate session. |

## Codebase guide

See [CodebaseGuide.md](CodebaseGuide.md) for the file map, screen/data flow, measurement details, backend contract, and debugging notes.

## License

See [LICENSE](LICENSE) for the Apache License 2.0 terms.
