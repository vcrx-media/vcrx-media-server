import Foundation
import Security

/// The sign-in: the token in the Keychain, on this device only, and the
/// server's address in the app's settings.
public enum TokenStore {
    private static let addressKey = "server"

    public static func load() -> ServerAPI? {
        guard let base = UserDefaults.standard.url(forKey: addressKey) else { return nil }
        var query = item
        query[kSecReturnData] = true
        var found: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &found) == errSecSuccess, let data = found as? Data else { return nil }
        return ServerAPI(base: base, token: String(decoding: data, as: UTF8.self))
    }

    /// False when the Keychain refuses: the sign-in then lasts until the app ends.
    @discardableResult
    public static func save(_ api: ServerAPI) -> Bool {
        clear()
        guard let token = api.token else { return false }
        var query = item
        query[kSecValueData] = Data(token.utf8)
        query[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        guard SecItemAdd(query as CFDictionary, nil) == errSecSuccess else { return false }
        UserDefaults.standard.set(api.base, forKey: addressKey)
        return true
    }

    public static func clear() {
        SecItemDelete(item as CFDictionary)
        UserDefaults.standard.removeObject(forKey: addressKey)
    }

    private static var item: [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: "vcrx.session", kSecAttrAccount: "token"]
    }
}
