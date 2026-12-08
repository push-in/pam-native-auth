<?php

declare(strict_types=1);

namespace Pam\Native\Auth;

use Closure;
use InvalidArgumentException;
use Pam\Native\Modules\NativeModuleResult;
use Pam\Native\Modules\NativeModules;

/**
 * Non-exportable ECDSA P-256 keys bound to this device: Android Keystore (StrongBox when available) or the
 * Apple Secure Enclave (Keychain fallback). The private key never leaves the platform keystore; PHP receives
 * the SPKI public key and SHA256withECDSA signatures (DER), both base64url without padding.
 *
 * Every call completes exactly once. A missing plugin, a missing key or a keystore error reports a failure
 * instead of throwing, so callers can always continue without a device proof.
 */
final class DeviceKey
{
    private const string MODULE = 'auth.devicekey';

    public const int MAX_MESSAGE_BYTES = 65536;

    /** @param Closure(AuthOperationState, ?string): void $complete Succeeded when the key exists, NotFound otherwise. */
    public static function exists(string $alias, Closure $complete): int
    {
        self::assertAlias($alias);

        return self::state('exists', ['alias' => $alias], $complete);
    }

    /**
     * Returns the public key for `$alias`, creating the key pair on first use.
     *
     * @param Closure(?DeviceKeyPublicKey, ?string): void $complete
     */
    public static function publicKey(string $alias, Closure $complete): int
    {
        self::assertAlias($alias);

        return NativeModules::call(self::MODULE, 'publicKey', ['alias' => $alias], static function (NativeModuleResult $result) use ($complete): void {
            $values = $result->succeeded() ? $result->values() : [];
            $key = $values['publicKey'] ?? null;
            $protection = DeviceKeyProtection::tryFrom(is_int($values['protection'] ?? null) ? $values['protection'] : 0);
            if (!is_string($key) || self::base64UrlDecode($key) === null || $protection === null) {
                $complete(null, $result->succeeded() ? 'Malformed device key response.' : $result->message());

                return;
            }
            $complete(new DeviceKeyPublicKey($key, $protection, ($values['created'] ?? false) === true), null);
        });
    }

    /**
     * Signs the UTF-8 bytes of `$message` with SHA256withECDSA. The signature is DER, base64url without padding.
     *
     * @param Closure(?string, ?string): void $complete
     */
    public static function sign(string $alias, string $message, Closure $complete): int
    {
        self::assertAlias($alias);
        if ($message === '' || strlen($message) > self::MAX_MESSAGE_BYTES || preg_match('//u', $message) !== 1) {
            throw new InvalidArgumentException('A signed message must be valid UTF-8 between 1 and 65536 bytes.');
        }

        return NativeModules::call(self::MODULE, 'sign', ['alias' => $alias, 'message' => $message], static function (NativeModuleResult $result) use ($complete): void {
            $signature = $result->succeeded() ? ($result->values()['signature'] ?? null) : null;
            if (!is_string($signature) || self::base64UrlDecode($signature) === null) {
                $complete(null, $result->succeeded() ? 'Malformed signature response.' : $result->message());

                return;
            }
            $complete($signature, null);
        });
    }

    /** @param Closure(AuthOperationState, ?string): void $complete Succeeded when a key was deleted, NotFound when none existed. */
    public static function delete(string $alias, Closure $complete): int
    {
        self::assertAlias($alias);

        return self::state('delete', ['alias' => $alias], $complete);
    }

    /**
     * Lowercase hex SHA-256 of a stable device identifier that survives reinstalls (Android ID, or a random
     * identifier in this iPhone's Keychain). The raw identifier never crosses the bridge.
     *
     * @param Closure(?string, ?string): void $complete
     */
    public static function deviceIdHash(Closure $complete): int
    {
        return NativeModules::call(self::MODULE, 'deviceIdHash', [], static function (NativeModuleResult $result) use ($complete): void {
            $hash = $result->succeeded() ? ($result->values()['hash'] ?? null) : null;
            if (!is_string($hash) || preg_match('/^[0-9a-f]{64}$/D', $hash) !== 1) {
                $complete(null, $result->succeeded() ? 'No stable device identifier is available.' : $result->message());

                return;
            }
            $complete($hash, null);
        });
    }

    public static function base64UrlEncode(string $bytes): string
    {
        return rtrim(strtr(base64_encode($bytes), '+/', '-_'), '=');
    }

    public static function base64UrlDecode(string $value): ?string
    {
        if ($value === '' || preg_match('/^[A-Za-z0-9_-]+$/D', $value) !== 1) {
            return null;
        }
        $decoded = base64_decode(strtr($value, '-_', '+/'), true);

        return $decoded === false || $decoded === '' ? null : $decoded;
    }

    /**
     * @param array<string, string> $payload
     * @param Closure(AuthOperationState, ?string): void $complete
     */
    private static function state(string $method, array $payload, Closure $complete): int
    {
        return NativeModules::call(self::MODULE, $method, $payload, static function (NativeModuleResult $result) use ($complete): void {
            if (!$result->succeeded()) {
                $complete(AuthOperationState::Failed, $result->message());

                return;
            }
            $state = AuthOperationState::tryFrom(is_int($result->values()['state'] ?? null) ? $result->values()['state'] : 0);
            $complete($state === AuthOperationState::Succeeded || $state === AuthOperationState::NotFound ? $state : AuthOperationState::Failed, null);
        });
    }

    private static function assertAlias(string $alias): void
    {
        if (preg_match('/^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/D', $alias) !== 1) {
            throw new InvalidArgumentException('Device key aliases must be 1-128 safe ASCII characters.');
        }
    }
}
