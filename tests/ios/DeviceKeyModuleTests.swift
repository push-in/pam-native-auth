import XCTest
import PamNative
import Security
@testable import PamAuth

final class DeviceKeyModuleTests: XCTestCase {
    private let module = DeviceKeyModule(secureEnclaveAvailable: false)
    private let alias = "test.device.\(UUID().uuidString)"

    override func tearDown() {
        _ = try? invoke("delete", ["alias": .text(alias)])
        super.tearDown()
    }

    func testCreatesP256KeyAndSignsVerifiableMessages() throws {
        let keyAlias: [String: WireValue] = ["alias": .text(alias)]
        let created: [String: WireValue]
        do {
            created = try invoke("publicKey", keyAlias)
        } catch DeviceKeyTestError.failed(let message) where message.contains("-34018") {
            throw XCTSkip("The test bundle has no Keychain entitlement (errSecMissingEntitlement).")
        }
        XCTAssertEqual(created["created"], .flag(true))
        XCTAssertEqual(created["protection"], .integer(1))
        let spki = try XCTUnwrap(decode(created["publicKey"]))
        XCTAssertEqual(spki.count, 91)
        XCTAssertEqual(spki.prefix(26).map { String(format: "%02x", $0) }.joined(), "3059301306072a8648ce3d020106082a8648ce3d030107034200")

        let message = "GET|/api/account|1793361600|bm9uY2U|c0ffee00-1234-4abc-9def-0123456789ab|hash"
        let signed = try invoke("sign", keyAlias.merging(["message": .text(message)]) { $1 })
        let signature = try XCTUnwrap(decode(signed["signature"]))
        let attributes: [String: Any] = [kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom, kSecAttrKeyClass as String: kSecAttrKeyClassPublic]
        let publicKey = try XCTUnwrap(SecKeyCreateWithData(spki.suffix(65) as CFData, attributes as CFDictionary, nil))
        XCTAssertTrue(SecKeyVerifySignature(publicKey, .ecdsaSignatureMessageX962SHA256, Data(message.utf8) as CFData, signature as CFData, nil))

        let again = try invoke("publicKey", keyAlias)
        XCTAssertEqual(again["created"], .flag(false))
        XCTAssertEqual(again["publicKey"], created["publicKey"])
        XCTAssertEqual(try invoke("delete", keyAlias)["state"], .integer(1))
        XCTAssertEqual(try invoke("exists", keyAlias)["state"], .integer(2))
    }

    func testRejectsUnsafeAliasesAndUnknownMethods() {
        XCTAssertThrowsError(try invoke("publicKey", ["alias": .text("../x")]))
        XCTAssertThrowsError(try invoke("publicKey", [:]))
        XCTAssertThrowsError(try invoke("sign", ["alias": .text(alias), "message": .text("")]))
        XCTAssertThrowsError(try invoke("export", ["alias": .text(alias)]))
    }

    func testBase64UrlHasNoPaddingOrUnsafeCharacters() {
        XCTAssertEqual(DeviceKeyModule.base64Url(Data([0xfb, 0xff])), "-_8")
    }

    private func decode(_ value: WireValue?) -> Data? {
        guard case let .text(text)? = value else { return nil }
        var base64 = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        base64 += String(repeating: "=", count: (4 - base64.count % 4) % 4)
        return Data(base64Encoded: base64)
    }

    private func invoke(_ method: String, _ values: [String: WireValue]) throws -> [String: WireValue] {
        let completed = expectation(description: method)
        var response: Result<[String: WireValue], Error>?
        module.invoke(method: method, payload: try WireMap.encode(values)) { status, payload in
            if status == .success {
                response = Result { try WireMap.decode(payload) }
            } else {
                response = .failure(DeviceKeyTestError.failed(String(data: payload, encoding: .utf8) ?? ""))
            }
            completed.fulfill()
        }
        wait(for: [completed], timeout: 10)
        return try XCTUnwrap(response).get()
    }
}

private enum DeviceKeyTestError: Error { case failed(String) }
