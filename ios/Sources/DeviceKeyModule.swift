import CryptoKit
import Foundation
import PamNative
import Security

/// Non-exportable ECDSA P-256 device keys: Secure Enclave when the device has one, otherwise a
/// this-device-only Keychain key. No method returns private key material.
public final class DeviceKeyModule: NativeModule, @unchecked Sendable {
    private static let aliasPrefix = "dev.pam.auth.devicekey."
    private static let idService = "dev.pam.auth.devicekey.id"
    // SPKI prefix for a P-256 key: with the 65-byte uncompressed point it forms the 91-byte DER key.
    private static let spkiHeader = Data([
        0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
        0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00,
    ])

    private let queue = DispatchQueue(label: "dev.pam.auth.devicekey", qos: .userInitiated)
    private let secureEnclaveAvailable: Bool

    public init() {
        self.secureEnclaveAvailable = SecureEnclave.isAvailable
    }

    init(secureEnclaveAvailable: Bool) {
        self.secureEnclaveAvailable = secureEnclaveAvailable
    }

    public func invoke(method: String, payload: Data, completion: @escaping ModuleCompletion) {
        let values: [String: WireValue]
        do { values = try WireMap.decode(payload) } catch {
            completion(.failure, Data(String(describing: error).utf8))
            return
        }
        queue.async { [self] in
            do {
                switch method {
                case "exists":
                    complete(["state": state(try findKey(alias(values)) != nil)], completion)
                case "publicKey":
                    complete(try publicKey(alias(values)), completion)
                case "sign":
                    guard case let .text(message)? = values["message"], !message.isEmpty, message.count <= 65_536 else {
                        throw DeviceKeyError.invalidMessage
                    }
                    complete(["signature": .text(try sign(alias(values), message))], completion)
                case "delete":
                    complete(["state": state(try delete(alias(values)))], completion)
                case "deviceIdHash":
                    complete(["state": .integer(1), "hash": .text(try deviceIdHash())], completion)
                default:
                    throw DeviceKeyError.unknownMethod
                }
            } catch {
                completion(.failure, Data(String(describing: error).utf8))
            }
        }
    }

    private func publicKey(_ alias: String) throws -> [String: WireValue] {
        let existing = try findKey(alias)
        let created = existing == nil
        let found = try existing ?? createKey(alias)
        let key = found.0
        let enclave = found.1
        guard let publicKey = SecKeyCopyPublicKey(key),
              let raw = SecKeyCopyExternalRepresentation(publicKey, nil) as Data?,
              raw.count == 65 else {
            throw DeviceKeyError.keyUnavailable
        }
        return [
            "publicKey": .text(Self.base64Url(Self.spkiHeader + raw)),
            "protection": .integer(enclave ? 3 : 1),
            "created": .flag(created),
        ]
    }

    private func sign(_ alias: String, _ message: String) throws -> String {
        guard let found = try findKey(alias) else { throw DeviceKeyError.keyUnavailable }
        var error: Unmanaged<CFError>?
        guard let signature = SecKeyCreateSignature(found.0, .ecdsaSignatureMessageX962SHA256, Data(message.utf8) as CFData, &error) as Data? else {
            throw DeviceKeyError.signingFailed
        }
        return Self.base64Url(signature)
    }

    private func findKey(_ alias: String) throws -> (SecKey, Bool)? {
        var query = keyQuery(alias)
        query[kSecReturnRef as String] = true
        query[kSecReturnAttributes as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let attributes = item as? [String: Any], let ref = attributes[kSecValueRef as String] else {
            throw DeviceKeyError.security(status)
        }
        let token = attributes[kSecAttrTokenID as String] as? String
        return ((ref as! SecKey), token == (kSecAttrTokenIDSecureEnclave as String))
    }

    private func createKey(_ alias: String) throws -> (SecKey, Bool) {
        if secureEnclaveAvailable, let key = generate(alias, enclave: true) { return (key, true) }
        guard let key = generate(alias, enclave: false) else { throw DeviceKeyError.keyUnavailable }
        return (key, false)
    }

    private func generate(_ alias: String, enclave: Bool) -> SecKey? {
        guard let access = SecAccessControlCreateWithFlags(
            nil, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly, enclave ? .privateKeyUsage : [], nil
        ) else { return nil }
        var attributes: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeySizeInBits as String: 256,
            kSecPrivateKeyAttrs as String: [
                kSecAttrIsPermanent as String: true,
                kSecAttrApplicationTag as String: Data(alias.utf8),
                kSecAttrAccessControl as String: access,
            ] as [String: Any],
        ]
        if enclave { attributes[kSecAttrTokenID as String] = kSecAttrTokenIDSecureEnclave }
        return SecKeyCreateRandomKey(attributes as CFDictionary, nil)
    }

    private func delete(_ alias: String) throws -> Bool {
        let status = SecItemDelete(keyQuery(alias) as CFDictionary)
        if status == errSecItemNotFound { return false }
        guard status == errSecSuccess else { throw DeviceKeyError.security(status) }
        return true
    }

    /// A random identifier kept in this device's Keychain (it survives reinstalls). Only its hash leaves.
    private func deviceIdHash() throws -> String {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: Self.idService,
            kSecAttrAccount as String: "device",
        ]
        var lookup = query
        lookup[kSecReturnData as String] = true
        lookup[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(lookup as CFDictionary, &item)
        var raw: String
        if status == errSecSuccess, let data = item as? Data, let saved = String(data: data, encoding: .utf8), !saved.isEmpty {
            raw = saved
        } else if status == errSecSuccess || status == errSecItemNotFound {
            raw = UUID().uuidString.lowercased()
            var insert = query
            insert[kSecValueData as String] = Data(raw.utf8)
            insert[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            SecItemDelete(query as CFDictionary)
            let added = SecItemAdd(insert as CFDictionary, nil)
            guard added == errSecSuccess else { throw DeviceKeyError.security(added) }
        } else {
            throw DeviceKeyError.security(status)
        }
        return SHA256.hash(data: Data(raw.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private func keyQuery(_ alias: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassKey,
            kSecAttrKeyClass as String: kSecAttrKeyClassPrivate,
            kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrApplicationTag as String: Data(alias.utf8),
        ]
    }

    private func alias(_ values: [String: WireValue]) throws -> String {
        guard case let .text(alias)? = values["alias"],
              alias.range(of: "^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$", options: .regularExpression) != nil else {
            throw DeviceKeyError.invalidAlias
        }
        return Self.aliasPrefix + alias
    }

    private func state(_ present: Bool) -> WireValue { .integer(present ? 1 : 2) }

    static func base64Url(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private func complete(_ values: [String: WireValue], _ completion: ModuleCompletion) {
        do { completion(.success, try WireMap.encode(values)) }
        catch { completion(.failure, Data(String(describing: error).utf8)) }
    }
}

private enum DeviceKeyError: Error {
    case invalidAlias
    case invalidMessage
    case unknownMethod
    case keyUnavailable
    case signingFailed
    case security(OSStatus)
}
