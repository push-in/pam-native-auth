# Changelog

## Unreleased

- Security (Android): `AuthVault` honours `CredentialAccessibility`. On
  Android 9 (API 28) and later, `WhenUnlocked` and `DeviceOnly` (the default)
  secrets use a second Keystore key created with `setUnlockedDeviceRequired`,
  which the Keystore refuses while the device is locked, as the iOS Keychain
  does. Before, every secret used one key readable after the first unlock,
  also with the device locked. `AfterFirstUnlock` keeps that key. Android 7
  and 8 have no such flag and behave as before. Each stored value now records
  its accessibility and key (`v2:<accessibility>:<key>:<ciphertext>`).
  **Change for users:** with the device locked, `retrieve()` of a
  `WhenUnlocked`/`DeviceOnly` secret fails with `Credential is unavailable
  while the device is locked`, and `store()` with `Credential cannot be stored
  while the device is locked`. Secrets stored by earlier versions stay
  readable and move to the `DeviceOnly` key on the first `retrieve()` with the
  device unlocked (their accessibility was never recorded, and `DeviceOnly` is
  the default); an app that reads them in the background while locked should
  store them again with `AfterFirstUnlock`.
- Build: `android/` is a standalone Gradle build of the module (as the PAM
  CLI generates it), for compiling, unit-testing, linting and running the
  module-level instrumented tests without an app.

## 0.5.2 - 2026-12-10

- Docs: `CredentialAccessibility::AfterFirstUnlock` and `::WhenUnlocked` secrets
  migrate to another device through iOS backups; only `DeviceOnly` (the default)
  keeps them on the device. No code changes.

## 0.5.1 - 2026-12-09

- Fixed: vault retrieval now completes with a failed state and no secret when
  the native module returns a textual error. Previously, decoding that error
  as a wire map could throw before the callback and leave callers waiting.
- Tests: asynchronous retrieval covers successful reads, missing credentials,
  denied reads and textual/empty native failures. No native code changes.

## 0.5.0 - 2026-12-08

- Added: `DeviceKey` (`auth.devicekey` module), non-exportable ECDSA P-256
  device keys for binding a session to the hardware. Android uses the
  Keystore, StrongBox when the device has one and the TEE otherwise; iOS uses
  the Secure Enclave, or a this-device-only Keychain key where there is none.
  `publicKey()` creates the key on first use and returns the 91-byte SPKI
  (base64url) with its `DeviceKeyProtection`; `sign()` returns a DER
  SHA256withECDSA signature (base64url); `exists()`, `delete()` and
  `deviceIdHash()` (SHA-256 of Android ID or of a Keychain identifier; the raw
  value never crosses the bridge). Every call completes once and fails closed
  through its callback; keystore work runs off the UI thread. No new
  permission or dependency.
- Tests: PHP bridge contracts (signatures verified with OpenSSL), Android
  instrumented keystore round trip (API 36), iOS XCTest.

## 0.4.5 - 2026-11-18

- Fixed: `Biometrics::authenticate()` called from `onMounted` under `pam dev`
  never completed on a Galaxy S10 (One UI 4, Android 12): the first hot
  reload restarts the PHP request right after the first mount, the open
  prompt kept answering the request that no longer existed, and pressing
  Cancel did nothing. The module now closes its prompt when PAM Native is
  about to reload (`HostEvents.prepareReload`), and a new request replaces
  an active prompt (the earlier request completes Cancelled) instead of
  answering Busy, on Android and iOS, as the legacy `biometrics` module
  already did. Reproduced and verified on the S10 (logcat: the prompt closes
  with error 5 before "Restarting PHP request for hot reload").
- Fixed: the legacy `biometrics` wire (`LegacyBiometrics`) does the same on
  every path, including the androidx.biometric prompt on Android 7.0-9 from
  0.4.4: a hot reload closes its prompt, and a new request answers the
  replaced one cancelled right away (androidx.biometric shares one prompt
  fragment per activity, so the replaced callback was not guaranteed to run).
- Tests: instrumented tests for replacement and reload closing, on both wires.

## 0.4.4 - 2026-11-18

- Fixed: LegacyBiometrics works on Android 7.0–9 through androidx.biometric (weak biometrics, fingerprint kind).

## 0.4.3 - 2026-11-17

- Android 7.0/7.1 support: the plugin declares minSdk 24 and every newer Android API it uses has a version check and fallback. Requires PAM Native 1.53.1 or later.

## 0.4.2 - 2026-11-17

- Fixed: `Biometrics::authenticate()` (`auth.biometrics`) on Android 9+ uses
  the platform BiometricPrompt, as the `biometrics` compatibility module does.
  With androidx.biometric's fragment-hosted prompt, pressing the cancel button
  on One UI 4 (Android 12, Galaxy S10) closed the prompt without reporting the
  error, so the PHP callback never ran and the screen stayed waiting. Success,
  cancel (button, back, app sent to background), lockout, unavailable and
  other errors all complete the callback; Android 8 keeps androidx.biometric.
- Tests: platform error mapping for every outcome (instrumented).

## 0.4.1

- Align AppCompat 1.7.1 with the host test configuration so biometric dependencies do not force an older test classpath.

## 0.4.0

- Owns the optional biometric compatibility capability extracted from the 1.46 core.
- Preserves PHP aliases and native contracts during migration.


## 0.3.2 - 2026-09-06

- Add `AuthVault::exists()` to check for a stored credential on Android and
  Apple platforms without returning or decrypting secret material.

## 0.3.1 - 2026-09-05

- Verify Android plugin lifecycle registration against the published PAM Native SDK.

## 0.3.0 - 2026-09-05

- Add system biometric authentication with sequential integer availability/result enums, cancellation, concurrency protection and lifecycle handling.
- Add native screen privacy with explicit reveal, Android screenshot/accessibility protection and iOS inactive-scene covers.
- Verify successful authentication, explicit cancellation and background privacy in the iOS simulator; verify Android system prompts and lifecycle behavior on API 36.
- Document that biometrics and vault access require an application-owned session gate.

## 0.2.1 - 2026-09-05

- Support PAM Native 1.x on PHP 8.5.
- Verify Android vault persistence across module instances, ciphertext integrity, replacement, and deletion on API 36.
## 0.1.0 - 2026-08-01

- Initial public release of the documented PAM Native package contract.
- Add bounded input validation, sequential integer protocol enums, automated
  package tests, and PHP 8.4/8.5 continuous integration.
