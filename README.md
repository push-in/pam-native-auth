<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/banner-dark.svg">
  <img src=".github/assets/banner-light.svg" width="880" alt="pam-native-auth: Secure sessions, encrypted credential vaults and OAuth 2.1/PKCE primitives for PAM Native.">
</picture>

**Credentials belong in the device vault, not in application storage.**<br>
Build secure sessions and OAuth 2.1/PKCE flows with Android Keystore and Apple Keychain primitives, biometric unlock and screen privacy, exposed through strict PHP APIs.

[![Packagist](https://img.shields.io/packagist/v/pushinbr/pam-native-auth?label=packagist&color=f53003)](https://packagist.org/packages/pushinbr/pam-native-auth)
[![Latest release](https://img.shields.io/github/v/release/push-in/pam-native-auth?label=release&color=e3a008)](https://github.com/push-in/pam-native-auth/releases/latest)
![PHP 8.5](https://img.shields.io/badge/php-8.5-777bb4)
[![CI](https://img.shields.io/github/actions/workflow/status/push-in/pam-native-auth/ci.yml?branch=main&label=ci)](https://github.com/push-in/pam-native-auth/actions/workflows/ci.yml)
[![License](https://img.shields.io/github/license/push-in/pam-native-auth?color=1f6feb)](LICENSE)

[Documentation](https://pamphp.com/packages/native-auth/) · [Install](#install) · [Quick example](#quick-example) · [Platforms](#platform-support) · [Permissions](#requirements) · [Docs](#docs) · [Issues](https://github.com/push-in/pam-native-auth/issues)

</div>

<a id="install"></a>
## <picture><img src=".github/assets/icons/terminal.svg" width="22" height="22" alt=""></picture> Install

Inside a PAM Native project, add only this capability:

```sh
pam composer require pushinbr/pam-native-auth
pam doctor --fix
```

Composer updates the normal `composer.json` and `composer.lock`; `pam doctor --fix` refreshes the generated native integration when required. Use `pam packages` to list direct requirements and `pam composer remove pushinbr/pam-native-auth` to uninstall. New to PAM? Create a project with `pam init my-app --template native` (see the [PAM Native overview](https://pamphp.com/native/overview/)), then come back here.

<a id="quick-example"></a>
## <picture><img src=".github/assets/icons/code.svg" width="22" height="22" alt=""></picture> Quick example

```php
<?php

use Pam\Native\Auth\AuthVault;
use Pam\Native\Auth\Pkce;

$pkce = Pkce::generate(); // Send $pkce->challenge to your OAuth 2.1 authorization server.

(new AuthVault())->store('session.refresh-token', $refreshToken, function ($state, $error): void {
    // AuthOperationState is an integer-backed enum.
});
```

The vault uses AES-256-GCM with a non-exportable Android Keystore key. On Apple platforms it uses a generic-password Keychain item and defaults to `WhenUnlockedThisDeviceOnly`. `CredentialAccessibility::AfterFirstUnlock` and `::WhenUnlocked` are not device-only on Apple platforms: the Keychain item goes into encrypted device and iCloud backups and is restored on a different device, so a stored session token keeps working there without a new login. Keep the default `DeviceOnly` for session and refresh tokens unless you need that migration. On Android 9 (API 28) and later, `WhenUnlocked` and `DeviceOnly` secrets use a second Keystore key created with `setUnlockedDeviceRequired`: the Keystore refuses it while the device is locked, so `retrieve()` and `store()` fail with `Credential is unavailable while the device is locked` (or `cannot be stored`) until the user unlocks, as the Keychain does on iOS. `AfterFirstUnlock` keeps working while locked, for background work. On Android 7 and 8 every value behaves as `AfterFirstUnlock`, because that Keystore flag does not exist there. Android Keystore keys never leave the device, so all three values stay out of Android backups. Secrets stored by earlier versions (which used the `AfterFirstUnlock` key for every value) are read as before and move to the `DeviceOnly` key on the first `retrieve()` while the device is unlocked; store them again with `AfterFirstUnlock` if background reads must keep working while locked. PKCE uses SHA-256 (`S256`) and a cryptographically random verifier.

Do not store user passwords. Store short-lived sessions or refresh tokens, rotate them server-side, and delete the local credential on logout or revocation.

<a id="platform-support"></a>
## <picture><img src=".github/assets/icons/grid.svg" width="22" height="22" alt=""></picture> Platform support

| Platform | Support | Notes |
| --- | --- | --- |
| Android | API 24+ (Android 7.0) | Android Keystore + AES-GCM; `androidx.biometric` 1.1.0 |
| iOS | 15.0+ | Security.framework Keychain, LocalAuthentication |
| PAM Native | 0.8.0 to < 2.0.0 | From `pam-native.plugin.json`; plugin protocol 1; current native certification uses SDK `1.0.16`; PHP 8.5+ |

<a id="requirements"></a>
## <picture><img src=".github/assets/icons/shield.svg" width="22" height="22" alt=""></picture> Permissions and requirements

| Platform | Declared by the plugin |
| --- | --- |
| Android | `android.permission.USE_BIOMETRIC`, `android.permission.USE_FINGERPRINT` |
| iOS | `NSFaceIDUsageDescription` ("Authenticate to unlock your account.") |

Platform SDKs, credentials, entitlements, physical hardware and store configuration remain application responsibilities. Passkeys and interactive OAuth authorization are deliberately separate from the vault because they require an app presentation context, associated domains and server-side challenge verification. Those flows will be added only with end-to-end app lifecycle support.

<a id="what-you-can-build"></a>
## <picture><img src=".github/assets/icons/sparkle.svg" width="22" height="22" alt=""></picture> What you can build

- Encrypted refresh-token and session storage
- OAuth 2.1 authorization-code flows with PKCE
- Logout, revocation and credential-rotation workflows
- Biometric unlock and concealed content after backgrounding
- Sessions bound to a hardware key, with signed requests a stolen token cannot reproduce

| | |
| --- | --- |
| **Native path** | Android Keystore (StrongBox) · Apple Keychain · Secure Enclave |
| **Application model** | Composer package + generated native integration |
| **Design rule** | Independent module; no feed, vertical or application template bundled |

<a id="api-guide"></a>
## <picture><img src=".github/assets/icons/code.svg" width="22" height="22" alt=""></picture> API guide

| API | Responsibility |
| --- | --- |
| `Biometrics` | Check availability and request system biometric authentication. |
| `ScreenPrivacy` | Conceal protected content until the application explicitly authorizes reveal. |
| `AuthVault` | Store, check, retrieve and delete encrypted secrets; `exists()` never returns secret material. |
| `DeviceKey` | Non-exportable ECDSA P-256 device keys: public key (SPKI), SHA256withECDSA signatures and a hashed stable device id. |
| `DeviceKeyPublicKey` / `DeviceKeyProtection` | Public key record and where the private key lives (software, TEE, StrongBox or Secure Enclave). |
| `Pkce` / `PkcePair` | Generate and verify OAuth 2.1 S256 PKCE material. |
| `CredentialAccessibility` | Choose the native credential accessibility policy on iOS and Android; only `DeviceOnly` (the default) keeps the secret out of iOS backups restored on another device. |
| `AuthOperationState` | Typed result state for vault operations. |

All coded states, kinds and variants are sequential integer-backed enums. Use enum cases in application code; do not depend on raw wire numbers.

<a id="biometric-unlock-and-screen-privacy"></a>
## <picture><img src=".github/assets/icons/eye.svg" width="22" height="22" alt=""></picture> Biometric unlock and screen privacy

`Biometrics` uses strong Android biometrics and biometric-only Apple LocalAuthentication. Results are explicit integer-backed enums; cancellation, unavailability, lockout, failure and concurrent requests never report authentication success.

`ScreenPrivacy` keeps content covered after backgrounding until the application explicitly calls `reveal`. Android also blocks screenshots on the protected Activity and conceals accessibility content. iOS covers inactive scene windows; it does not prevent screenshots.

These primitives do not implement an application session gate or cryptographically bind vault retrieval to biometric authentication. Gate credential access, request dispatch and navigation together; validate session expiry and revocation with your backend before revealing private content.

<a id="device-keys"></a>
## <picture><img src=".github/assets/icons/shield.svg" width="22" height="22" alt=""></picture> Device-bound keys

`DeviceKey` creates an ECDSA P-256 key pair inside the Android Keystore (StrongBox when the device has one, otherwise the TEE) or the Apple Secure Enclave (a this-device-only Keychain key where there is no enclave, such as the Simulator). The private key cannot be exported; PHP only receives the public key and signatures.

```php
use Pam\Native\Auth\DeviceKey;
use Pam\Native\Auth\DeviceKeyPublicKey;

DeviceKey::publicKey('device.alice', function (?DeviceKeyPublicKey $key, ?string $error): void {
    // $key->publicKey: SubjectPublicKeyInfo DER (91 bytes), base64url. Register it with your backend.
});

DeviceKey::sign('device.alice', "GET|/api/profile|{$timestamp}|{$nonce}", function (?string $signature, ?string $error): void {
    // SHA256withECDSA over the UTF-8 message, DER, base64url. null on any failure.
});

DeviceKey::deviceIdHash(fn (?string $sha256Hex) => /* the raw identifier never crosses the bridge */ null);
DeviceKey::delete('device.alice', fn ($state) => null); // on logout or revocation
```

Every call completes exactly once and reports failures through the callback (no key, missing plugin in an older binary, keystore error), so a request can always go out without a proof. Calls run off the UI thread; StrongBox signatures can take a few hundred milliseconds, so bound them with a timeout on the request path. Keys survive app restarts; on iOS they also survive a reinstall, so delete and re-register when your own install state is gone. Verify signatures server-side with `openssl_verify($message, $der, $spkiPem, OPENSSL_ALGO_SHA256)`; signatures are not normalized to low-S, so normalize before sending if your verifier requires it. See [docs/device-keys.md](docs/device-keys.md).

<a id="production-checklist"></a>
## <picture><img src=".github/assets/icons/shield.svg" width="22" height="22" alt=""></picture> Production checklist

- Keep access tokens short-lived and rotate refresh tokens server-side.
- Delete credentials on logout, revocation or account removal.
- Never log secrets, verifiers, authorization codes or token responses.
- Run `pam doctor`, `pam test` and a signed release build on every supported platform.
- Exercise denial, cancellation, backgrounding, process restart and offline behavior before release.

Security vulnerabilities should be reported through the repository security policy or GitHub private vulnerability reporting, not a public issue.

<a id="troubleshooting"></a>
## <picture><img src=".github/assets/icons/bug.svg" width="22" height="22" alt=""></picture> Troubleshooting

- **Vault callbacks fail:** confirm the app is active and inspect the callback error.
- **OAuth challenge mismatch:** preserve the exact verifier until the authorization callback.
- **Credentials disappear after reinstall:** device-only storage is intentionally app-scoped.
- **Native integration is stale:** run `pam doctor --fix`, rebuild the native host, and inspect the first reported diagnostic.

<a id="docs"></a>
## <picture><img src=".github/assets/icons/book.svg" width="22" height="22" alt=""></picture> Docs

- [PAM Native overview](https://pamphp.com/native/overview/)
- [PAM introduction](https://pamphp.com/introduction/)
- [Biometrics API](docs/biometrics.md)
- [Screen privacy API and lifecycle](docs/screen-privacy.md)
- [Device-bound keys](docs/device-keys.md)
- [Native validation evidence and limitations](docs/native-validation.md)
- [Plugin lifecycle compatibility](docs/plugin-lifecycle-compatibility.md)
- [Plugin and native capability model](https://pamphp.com/native/plugins/)
- [Changelog](CHANGELOG.md)
- [Report an issue](https://github.com/push-in/pam-native-auth/issues)

<a id="pam-ecosystem"></a>
## <picture><img src=".github/assets/icons/plug.svg" width="22" height="22" alt=""></picture> Part of the PAM ecosystem

<p align="center"><picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/pam-wordmark-dark.svg">
  <img src=".github/assets/pam-wordmark-light.svg" height="56" alt="PAM">
</picture></p>

PAM runs PHP natively on servers, desktops and phones. This repository is one piece of it.

| [**PAM**](https://github.com/push-in/pam) | [**PAM Desktop**](https://github.com/push-in/pam-desktop) | [**PAM Native**](https://github.com/push-in/pam-native) | [**Ecosystem**](https://github.com/push-in/pam#ecosystem) |
| --- | --- | --- | --- |
| the runtime and CLI | native desktop apps in PHP | native Android and iOS apps in PHP | every official package and plugin |

<sub>Docs: [pamphp.com](https://pamphp.com/introduction/) · [Issues](https://github.com/push-in/pam-native-auth/issues)</sub>

<p align="center"><sub><a href="LICENSE">Apache License 2.0</a> · Made in Brazil by Pushin</sub></p>
