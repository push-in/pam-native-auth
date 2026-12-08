# Device-bound keys

`Pam\Native\Auth\DeviceKey` (native module `auth.devicekey`) keeps an ECDSA P-256 private key in the platform keystore and signs messages with it. Use it to bind a session to one installation: the server stores the public key, and every request carries a signature over the request and a hash of the bearer token, so a copied token alone is not enough.

## API

| Method | Result |
| --- | --- |
| `publicKey(string $alias, Closure(?DeviceKeyPublicKey, ?string))` | Creates the key on first use. `publicKey` is the SubjectPublicKeyInfo DER (91 bytes) in base64url without padding; `protection` is a `DeviceKeyProtection`; `created` tells whether this call generated it. |
| `sign(string $alias, string $message, Closure(?string, ?string))` | SHA256withECDSA over the UTF-8 bytes of `$message` (1 to 65536 bytes), DER-encoded, base64url. |
| `exists(string $alias, Closure(AuthOperationState, ?string))` | `Succeeded` or `NotFound`. |
| `delete(string $alias, Closure(AuthOperationState, ?string))` | `Succeeded` when a key was deleted, `NotFound` when none existed. |
| `deviceIdHash(Closure(?string, ?string))` | Lowercase hex SHA-256 of Android ID, or of a random identifier kept in this iPhone's Keychain. Both survive reinstalls; the raw value never reaches PHP. |

Aliases are 1-128 characters of `A-Z a-z 0-9 . _ : -` starting with a letter or digit, and are namespaced natively (`dev.pam.auth.devicekey.<alias>`). Invalid aliases and messages throw `InvalidArgumentException` before anything crosses the bridge. Everything else, including an older binary without the module, completes the callback with `null`/`Failed` and an error message.

## Platforms

| Platform | Key storage | `DeviceKeyProtection` |
| --- | --- | --- |
| Android 9+ with `FEATURE_STRONGBOX_KEYSTORE` | StrongBox (falls back to the TEE if StrongBox refuses the key) | `SecureElement` |
| Android 7.0+ | Keystore TEE | `TrustedEnvironment` (`Software` on devices without secure hardware) |
| iOS 15+ with Secure Enclave | Secure Enclave, `AfterFirstUnlockThisDeviceOnly` | `SecureElement` |
| iOS Simulator / no enclave | Keychain key, `AfterFirstUnlockThisDeviceOnly` | `Software` |

Keystore work runs on a single background thread (Android) or a serial queue (iOS). StrongBox and the Secure Enclave are slower than the TEE; on a request path, bound `sign()` with a timer and send the request without a proof when it does not answer in time.

## Server-side verification

```php
$der = base64_decode(strtr($publicKey, '-_', '+/'));            // 91 bytes
$pem = "-----BEGIN PUBLIC KEY-----\n".chunk_split(base64_encode($der), 64, "\n")."-----END PUBLIC KEY-----\n";
$ok = openssl_verify($message, base64_decode(strtr($signature, '-_', '+/')), $pem, OPENSSL_ALGO_SHA256) === 1;
```

Signatures come straight from the keystore, so `s` can be in either half of the curve order. Verifiers that reject malleable signatures (low-S only) need the caller to normalize: when `s > n/2`, replace it with `n - s` and re-encode the DER.

Register keys only after a fresh, strongly authenticated login and a server-issued challenge, and include a hash of the bearer token, a timestamp and a single-use nonce in every signed message.

## Lifecycle

- Android keys are removed with the app. iOS keys survive a reinstall: when your own install state is gone, call `delete()` before registering again instead of reusing an old key.
- Delete the key on logout and when the server revokes the device.
- The key is not gated by biometrics or the device passcode, so it can sign while the app runs in the foreground without a prompt.

## Validation

- PHP bridge contracts: `php tests/device-key.php` (signatures produced by a real P-256 key are verified with OpenSSL; malformed or missing native answers fail closed).
- Android instrumented: `DeviceKeyModuleTest` (key creation, 91-byte SPKI, signature verified with `java.security`, private key not exportable, delete, stable device hash), passed on an API 36 emulator on 2026-12-08.
- iOS: `DeviceKeyModuleTests` runs in the iOS workflow on the Simulator (software key path); the Secure Enclave path needs a physical device.
