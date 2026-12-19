<?php

declare(strict_types=1);

namespace Pam\Native\Auth;

/**
 * When an AuthVault secret can be read: the Keychain accessibility on Apple platforms, and the
 * Keystore key on Android (API 28+: `WhenUnlocked` and `DeviceOnly` use a key the Keystore
 * refuses while the device is locked; below API 28 every value behaves as `AfterFirstUnlock`).
 * Android Keystore keys never leave the device, so no value reaches another device there.
 */
enum CredentialAccessibility: int
{
    /** Readable after the first unlock, also while locked; iOS: included in backups restored on another device. */
    case AfterFirstUnlock = 1;
    /** Readable while unlocked; iOS: included in backups restored on another device. */
    case WhenUnlocked = 2;
    /** Readable while unlocked, never restored on another device (the default). */
    case DeviceOnly = 3;
}
