# PDVoiceCare

PDVoiceCare is an Android final-project app for guided vocal practice for people with Parkinson's disease. Patients read short everyday phrases and receive feedback about their recorded speaking level.

Levels are measured on the phone in **dBFS**, relative to digital full scale. The app compares each usable attempt with the target saved in that patient's practice plan.

## Features currently implemented

- Supabase email/password sign-in and patient/clinician account roles.
- First-login password changes for accounts marked `first_login`.
- Role-based navigation and account appearance settings: light, dark, or system theme.
- Patient plans loaded from Supabase with five phrases and an individual speaking target.
- A microphone check before practice: two seconds of quiet-room audio followed by a short sample phrase.
- Mono PCM16 recording with `AudioRecord` and a shared frame-level measurement path for setup and practice.
- Large phrase text, text-size controls, a live speaking meter, and optional device read-aloud.
- Optional on-device word checking when a compatible installed recognizer is available.
- Two retries per phrase, Continue, Pause/Resume, and End practice.
- Automatic recording cancellation when the practice screen pauses or leaves the foreground.
- Session summaries, saved attempt results, daily totals, and patient history/calendar views.
- Private pending-save files that can be retried after an upload fails.

The clinician interface uses real account assignments, but its charts and goal/feedback forms currently use demo content. The patient's clinician-feedback notes also still come from demo fixtures.

## Requirements

- Android Studio compatible with the project's Android Gradle Plugin `9.5.0`.
- Android SDK Platform `37`; the app's minimum Android version is API `24`.
- A configured Gradle JDK. The repository's `gradle/gradle-daemon-jvm.properties` requests Java `25` for the Gradle daemon. Java source compatibility is set separately to Java `11`.
- Internet access for the first Gradle sync, Supabase sign-in, plan loading, and cloud saves.
- A provisioned Supabase project with the schema, policies, view, and RPC described in [the database setup guide](CodebaseGuide.md#database-setup).
- A physical Android handset for microphone testing.

Word checking requires Android 13/API 33 or newer, a compatible on-device recognition service, and an installed English model. Read-aloud requires an installed offline English TTS voice. These features are optional; unavailable word checking is not treated as an incorrect phrase.

## Set up and run

1. Clone the repository, then open its root folder in Android Studio.
2. Install SDK Platform 37 and let Gradle sync. Check the Gradle JDK settings if Java/toolchain resolution fails.
3. Prepare the Supabase backend. The [codebase guide](CodebaseGuide.md#database-setup) contains reference SQL for a new project and instructions for creating account profiles and practice plans.
4. Open [SupabaseProvider.kt](app/src/main/java/com/example/final_project/data/remote/SupabaseProvider.kt). Set `supabaseUrl` and `supabaseKey` to your project's URL and **publishable** key. Use a publishable key in the app; administrative/secret keys belong outside the Android client.
5. Create confirmed email/password accounts in Supabase Authentication and matching `profiles` rows. Roles must be `PATIENT` or `CLINICIAN`. Assign each patient to the appropriate clinician UUID and create their `practice_plans` row.
6. Connect your handset with USB debugging enabled, select the `app` run configuration, and run the app.
7. Sign in as a patient, choose **Start practice**, and allow microphone access when requested.

The current client keeps sign-in in memory. Restarting the app process requires signing in again.

### Run a practice session

1. Choose a quiet room and hold the phone near your mouth as you would on a speakerphone call.
2. Start the microphone check. Stay quiet for its two-second countdown.
3. Say “Good morning” in your usual voice and tap **I'm done**.
4. After **Microphone ready**, tap **Begin practice**.
5. Read each phrase, then tap **I'm done**. Use **Hear phrase** if desired; recording resumes after narration.
6. Retry or continue through the five phrases, then finish and review the summary.

A phrase counts as practiced when it has a usable reading. Retries do not count as extra phrases. The setup phrase never contributes to the daily goal or changes the assigned target.

If saving fails, keep the summary open and use **Retry save**. Pending files on this phone are also retried when practice is opened again for the same account. A successful cloud save is shown as **Practice saved.**

## Build and tests

From the project root, with Java configured for the terminal:

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

On Windows, use `gradlew.bat`. You can also build and run the test classes through Android Studio.

Unit tests cover the RMS calculation, constant-offset removal, amplitude differences, quiet-room cutoff, minimum usable duration, unrounded scoring, word matching, feedback priority, and phrase summary counts. The existing instrumented test can be run on a device with `:app:connectedDebugAndroidTest`.

The latest comments/documentation update passed the debug build and all 15 unit tests. Physical handset checks are still needed for microphone behavior, installed recognition services, and live backend saving.

## Handset checks

| Check | Expected behavior |
| --- | --- |
| Comfortable phrase | A usable level is shown and compared with the saved target. |
| Soft but measurable phrase | A lower level is shown; below-target feedback asks for a little more volume if comfortable. |
| Silence, then I'm done | The attempt has no usable reading; the saved level is NULL. |
| Hear phrase | The microphone measurement starts after read-aloud finishes. |
| Pause, rotate, lock the phone, or leave the app | Recording stops and unfinished audio is discarded. |
| Disconnect the network after loading a plan, then finish | Saving can be retried without creating a duplicate session. |

## Codebase guide

See [CodebaseGuide.md](CodebaseGuide.md) for the file map, screen/data flow, measurement details, backend contract, and debugging notes.

## License

See [LICENSE](LICENSE) for the Apache License 2.0 terms.
