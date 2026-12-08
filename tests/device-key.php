<?php

declare(strict_types=1);

require $argv[1] ?? dirname(__DIR__).'/vendor/autoload.php';
spl_autoload_register(static function (string $class): void {
    $prefix = 'Pam\\Native\\Auth\\';
    if (!str_starts_with($class, $prefix)) return;
    $file = dirname(__DIR__).'/src/'.substr($class, strlen($prefix)).'.php';
    if (is_file($file)) require $file;
}, prepend: true);

use Pam\Native\Auth\AuthOperationState;
use Pam\Native\Auth\DeviceKey;
use Pam\Native\Auth\DeviceKeyProtection;
use Pam\Native\Auth\DeviceKeyPublicKey;
use Pam\Native\Internal\Wire;
use Pam\Native\ModuleResultStatus;
use Pam\Native\Modules\NativeModules;
use Pam\Native\Modules\NativeModuleTransport;

/** Answers from a real P-256 key held in PHP, as the platform keystore would. */
$transport = new class implements NativeModuleTransport {
    /** @var list<array{module: string, method: string, payload: array<string, mixed>}> */
    public array $calls = [];
    public ?OpenSSLAsymmetricKey $key = null;
    /** @var array<string, mixed>|null */
    public ?array $override = null;
    public bool $fail = false;

    public function invoke(int $requestId, string $module, string $method, string $payload, Closure $complete): void
    {
        $values = Wire::decodeMap($payload);
        $this->calls[] = ['module' => $module, 'method' => $method, 'payload' => $values];
        if ($this->fail) {
            $complete(ModuleResultStatus::Failure, 'Unknown native module '.$module);
            return;
        }
        if ($this->override !== null) {
            $complete(ModuleResultStatus::Success, Wire::map($this->override));
            return;
        }
        $complete(ModuleResultStatus::Success, Wire::map(match ($method) {
            'exists' => ['state' => $this->key === null ? 2 : 1],
            'publicKey' => $this->publicKey(),
            'sign' => ['signature' => $this->sign((string) $values['message'])],
            'delete' => ['state' => $this->delete()],
            'deviceIdHash' => ['state' => 1, 'hash' => hash('sha256', 'android-id')],
            default => throw new LogicException($method),
        }));
    }

    /** @return array<string, mixed> */
    private function publicKey(): array
    {
        $created = $this->key === null;
        $this->key ??= openssl_pkey_new(['private_key_type' => OPENSSL_KEYTYPE_EC, 'curve_name' => 'prime256v1']) ?: null;
        $pem = (string) openssl_pkey_get_details($this->key)['key'];
        $der = base64_decode(preg_replace('/-----[^-]+-----|\s+/', '', $pem) ?? '', true);

        return ['publicKey' => DeviceKey::base64UrlEncode((string) $der), 'protection' => 2, 'created' => $created];
    }

    private function delete(): int
    {
        $existed = $this->key !== null;
        $this->key = null;

        return $existed ? 1 : 2;
    }

    private function sign(string $message): string
    {
        openssl_sign($message, $signature, $this->key, OPENSSL_ALGO_SHA256);

        return DeviceKey::base64UrlEncode($signature);
    }
};

$tests = [];
$test = static function (string $name, Closure $run) use (&$tests): void { $tests[$name] = $run; };
$assert = static function (bool $condition, string $message): void {
    if (!$condition) throw new RuntimeException($message);
};

$test('public key is a 91-byte P-256 SPKI and signatures verify with it', static function () use ($transport, $assert): void {
    $key = null;
    DeviceKey::publicKey('device.user-1', static function (?DeviceKeyPublicKey $value) use (&$key): void { $key = $value; });
    $assert($key instanceof DeviceKeyPublicKey && $key->created && $key->protection === DeviceKeyProtection::TrustedEnvironment, 'publicKey must decode the record');
    $assert(strlen($key->der()) === 91, 'SPKI must be 91 bytes');
    $assert(bin2hex(substr($key->der(), 0, 26)) === '3059301306072a8648ce3d020106082a8648ce3d030107034200', 'SPKI header must be P-256');
    $assert($transport->calls[0]['module'] === 'auth.devicekey' && $transport->calls[0]['payload'] === ['alias' => 'device.user-1'], 'publicKey must send only the alias');

    $message = 'GET|/api/account|1793361600|nonce|c0ffee00-1234-4abc-9def-0123456789ab|hash';
    $signature = null;
    DeviceKey::sign('device.user-1', $message, static function (?string $value) use (&$signature): void { $signature = $value; });
    $assert(is_string($signature) && preg_match('/^[A-Za-z0-9_-]+$/D', $signature) === 1, 'signature must be base64url without padding');
    $pem = "-----BEGIN PUBLIC KEY-----\n".chunk_split(base64_encode($key->der()), 64, "\n")."-----END PUBLIC KEY-----\n";
    $assert(openssl_verify($message, (string) DeviceKey::base64UrlDecode($signature), $pem, OPENSSL_ALGO_SHA256) === 1, 'signature must verify');

    $again = null;
    DeviceKey::publicKey('device.user-1', static function (?DeviceKeyPublicKey $value) use (&$again): void { $again = $value; });
    $assert($again?->created === false && $again->publicKey === $key->publicKey, 'an existing key is reused');
});

$test('exists and delete report Succeeded or NotFound', static function () use ($transport, $assert): void {
    $states = [];
    $record = static function (AuthOperationState $state) use (&$states): void { $states[] = $state; };
    DeviceKey::exists('device.user-1', $record);
    DeviceKey::delete('device.user-1', $record);
    DeviceKey::exists('device.user-1', $record);
    DeviceKey::delete('device.user-1', $record);
    $assert($states === [AuthOperationState::Succeeded, AuthOperationState::Succeeded, AuthOperationState::NotFound, AuthOperationState::NotFound], 'state sequence');
});

$test('device id arrives hashed and the raw value is never requested', static function () use ($transport, $assert): void {
    $transport->calls = [];
    $hash = null;
    DeviceKey::deviceIdHash(static function (?string $value) use (&$hash): void { $hash = $value; });
    $assert($hash === hash('sha256', 'android-id'), 'hash');
    $assert($transport->calls[0]['payload'] === [], 'deviceIdHash sends no payload');
});

$test('missing module, malformed answers and unknown states fail closed without throwing', static function () use ($transport, $assert): void {
    $transport->fail = true;
    $results = [];
    DeviceKey::publicKey('a', static function (?DeviceKeyPublicKey $key, ?string $error) use (&$results): void { $results[] = [$key, $error]; });
    DeviceKey::sign('a', 'm', static function (?string $signature, ?string $error) use (&$results): void { $results[] = [$signature, $error]; });
    DeviceKey::deviceIdHash(static function (?string $hash, ?string $error) use (&$results): void { $results[] = [$hash, $error]; });
    DeviceKey::exists('a', static function (AuthOperationState $state, ?string $error) use (&$results): void { $results[] = [$state, $error]; });
    $assert(count($results) === 4, 'every call completes once');
    foreach ($results as [$value, $error]) {
        $assert(($value === null || $value === AuthOperationState::Failed) && is_string($error) && str_contains($error, 'auth.devicekey'), 'failure is reported');
    }
    $transport->fail = false;

    foreach ([
        ['publicKey' => 'not base64!', 'protection' => 2],
        ['publicKey' => 'AAAA', 'protection' => 9],
        ['publicKey' => 'AAAA'],
        ['signature' => 'x=='],
        ['hash' => 'ABC'],
        ['state' => 3],
        [],
    ] as $override) {
        $transport->override = $override;
        $seen = [];
        DeviceKey::publicKey('a', static function (?DeviceKeyPublicKey $key) use (&$seen): void { $seen[] = $key; });
        DeviceKey::sign('a', 'm', static function (?string $signature) use (&$seen): void { $seen[] = $signature; });
        DeviceKey::deviceIdHash(static function (?string $hash) use (&$seen): void { $seen[] = $hash; });
        DeviceKey::delete('a', static function (AuthOperationState $state) use (&$seen): void { $seen[] = $state === AuthOperationState::Failed ? null : $state; });
        $assert($seen === [null, null, null, null], 'malformed answer must fail closed: '.json_encode($override));
    }
    $transport->override = null;
});

$test('aliases and messages are validated before crossing the bridge', static function () use ($transport, $assert): void {
    $transport->calls = [];
    foreach ([
        static fn () => DeviceKey::publicKey('../escape', static function (): void {}),
        static fn () => DeviceKey::exists('', static function (): void {}),
        static fn () => DeviceKey::delete(str_repeat('a', 129), static function (): void {}),
        static fn () => DeviceKey::sign('ok', '', static function (): void {}),
        static fn () => DeviceKey::sign('ok', "\xff\xfe", static function (): void {}),
        static fn () => DeviceKey::sign('ok', str_repeat('a', DeviceKey::MAX_MESSAGE_BYTES + 1), static function (): void {}),
    ] as $index => $call) {
        try {
            $call();
            $assert(false, "case {$index} must be rejected");
        } catch (InvalidArgumentException) {
        }
    }
    $assert($transport->calls === [], 'nothing reaches the native module');
});

$test('base64url round trip', static function () use ($assert): void {
    foreach (['', "\x00", "\xfb\xff", random_bytes(91)] as $bytes) {
        $encoded = DeviceKey::base64UrlEncode($bytes);
        $assert(!str_contains($encoded, '=') && !str_contains($encoded, '+') && !str_contains($encoded, '/'), 'url alphabet');
        $assert($bytes === '' ? DeviceKey::base64UrlDecode($encoded) === null : DeviceKey::base64UrlDecode($encoded) === $bytes, 'round trip');
    }
});

NativeModules::useTransport($transport);
$failed = 0;
try {
    foreach ($tests as $name => $run) {
        try { $run(); fwrite(STDOUT, "PASS {$name}\n"); }
        catch (Throwable $error) { $failed++; fwrite(STDERR, "FAIL {$name}: {$error->getMessage()}\n"); }
    }
} finally { NativeModules::useTransport(null); }
fwrite(STDOUT, sprintf("%d device key tests, %d failures\n", count($tests), $failed));
exit($failed === 0 ? 0 : 1);
