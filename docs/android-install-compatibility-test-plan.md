# PeopleHub Android Installation Compatibility Test Plan

## Release gate (must pass before public release)

1. Confirm the candidate APK package is `com.peoplehub.app`.
2. Confirm candidate `versionCode` is strictly greater than the installed production version for an upgrade test.
3. Verify APK signature with Android SDK `apksigner verify --verbose`.
4. Extract signer SHA-256 and compare with the newest published production `PeopleHub.apk`; any mismatch blocks rollout.
5. Install the candidate over the existing PeopleHub installation on the release owner's Samsung device (SM-G770F / Android version recorded by tester). Do not uninstall first.
6. Confirm Android completes the package install and PeopleHub launches.
7. Confirm Firebase login, email verification state, existing profile, and user content remain intact.
8. Test the in-app updater: check → download → SHA-256 verification → Android installer approval → successful update.
9. Test cancel and retry: cancellation must not delete the verified APK or loop repeated installer prompts; retry should reuse the APK.
10. Record outcome, Android version, One UI version, APK SHA-256, and exact error text. No release until critical cases pass.

## Device / API coverage

| Tier | Android API | Coverage | Required scenarios |
|---|---:|---|---|
| Minimum supported | 24 (Android 7) | Emulator/device if available | Fresh install, launch, auth |
| Older | 28 (Android 9) | Emulator/device | Direct APK install, upgrade |
| Mid-range | 30–32 (Android 11–12L) | Emulator/device | Installer flow, storage behavior |
| Samsung baseline | Record actual API / One UI | Physical SM-G770F | Upgrade-over-install, updater, cancel/retry |
| Android 13 | 33 | Physical/emulator | Package installer and notification behavior |
| Android 14 | 34 | Physical/emulator | Install permission and package verification |
| Android 15 | 35 | Physical/emulator | Target-SDK behavior, upgrade |
| Android 16 | 36 | Emulator/device when available | Forward-compatibility smoke test |

## Failure triage

- `INSTALL_FAILED_VERIFICATION_FAILURE` / `Install not allowed`: investigate device policy, package verification, Samsung Auto Blocker/security settings, and installer source policy. Capture the device's exact UI and logs; do not weaken APK signing or bypass Android approval.
- `INSTALL_FAILED_UPDATE_INCOMPATIBLE`: signer mismatch; compare signer SHA-256 with the installed app's signer. Block release.
- `INSTALL_FAILED_VERSION_DOWNGRADE`: candidate versionCode is not greater than installed versionCode. Block upgrade test; do not uninstall user's app/data as a workaround.
- `INSTALL_PARSE_FAILED` or SDK incompatibility: inspect manifest, APK structure, minSdk, ABI, and build output.
- Download/hash failure: retain logs and reject the candidate APK; never install an unverified APK.

## Evidence checklist

For every test, record: pass/fail, device model, Android API, One UI/manufacturer build, installed and candidate version codes, install route (direct/updater), signer SHA-256, APK SHA-256, exact failure code/message, and timestamp.

Compatibility claims must be limited to tested devices/API levels. Emulator success does not replace a physical Samsung installation test.
