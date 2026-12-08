<?php

declare(strict_types=1);

namespace Pam\Native\Auth;

/** Where the private half of a device key lives. */
enum DeviceKeyProtection: int
{
    /** Platform keystore without hardware isolation (for example the iOS Simulator). */
    case Software = 1;
    /** Android trusted execution environment. */
    case TrustedEnvironment = 2;
    /** Android StrongBox or the Apple Secure Enclave. */
    case SecureElement = 3;
}
