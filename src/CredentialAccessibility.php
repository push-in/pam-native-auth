<?php

declare(strict_types=1);

namespace Pam\Native\Auth;

/**
 * Keychain accessibility of an AuthVault secret on Apple platforms; Android ignores it (the
 * Keystore key never leaves the device).
 */
enum CredentialAccessibility: int
{
    /** Readable after the first unlock; included in backups restored on another device. */
    case AfterFirstUnlock = 1;
    /** Readable while unlocked; included in backups restored on another device. */
    case WhenUnlocked = 2;
    /** Readable while unlocked, never restored on another device (the default). */
    case DeviceOnly = 3;
}
