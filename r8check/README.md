# r8check

An app minified by R8 that shows one of each thing the replay capture reads from Compose by reflection. Never published.
The unit tests run unminified, so only this module notices when R8 removes or renames something the capture needs.

- `./gradlew check` runs `verifyR8`: the kept members and package are in R8's mapping. No device needed.
- On an emulator, the capture itself:

  ```sh
  ./gradlew :r8check:assembleRelease
  adb install -r r8check/build/outputs/apk/release/r8check-release.apk
  adb shell am start -n app.babyzzz.telemetrykit.r8check/.MainActivity
  adb logcat -s R8Check:I        # a PASS or FAIL line per check, then RESULT
  ```

Add a check to `MainActivity` with every new reflective read, and its keep rule to `androidx/consumer-rules.pro`.
