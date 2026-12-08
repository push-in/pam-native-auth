<?php

declare(strict_types=1);

namespace Pam\Native\Auth;

/** Public half of a device key: an ECDSA P-256 SubjectPublicKeyInfo (91 DER bytes), base64url without padding. */
final readonly class DeviceKeyPublicKey
{
    public function __construct(
        public string $publicKey,
        public DeviceKeyProtection $protection,
        public bool $created,
    ) {}

    /** The DER-encoded SubjectPublicKeyInfo. */
    public function der(): string
    {
        return DeviceKey::base64UrlDecode($this->publicKey) ?? '';
    }
}
