import Foundation

/// Issue #476: multi-account support, phase 1.
///
/// Scope: this manages a roster of saved auth sessions and switches which
/// one's token is "active" (the single fixed Keychain slot AuthStore,
/// APIClient, background refresh, and the TTL widget all already read from).
/// Switching accounts therefore does NOT isolate per-account app data by
/// *keying* it per account — the vault list cache, tags (VaultTagStore),
/// action history (VaultActionLog), vault merge decisions (VaultMergeStore),
/// dedup log (DuplicateVaultLogger), and notification history
/// (NotificationDeliveryLog) all still use global, device-wide UserDefaults
/// keys, not an account-scoped key. (#944): rather than rekey five separate
/// legacy stores per account, isolation is achieved by clearing all of them
/// outright on every real account change (`switchTo`), account removal
/// (`removeAccount`), and sign-out (`AuthStore.signOut()`) — see
/// `docs/security-guidelines.md` for why clearing was chosen over rekeying.
/// A user switching accounts therefore sees a fresh vault list fetched from
/// the server for the new session, with no locally-only data (tags, history,
/// merges, logs) carried over from the previous account, even for a vault ID
/// both accounts happen to share.
struct Account: Codable, Identifiable, Equatable {
    let id: String
    var label: String
    let addedAt: Date
}

@MainActor
final class AccountManager: ObservableObject {
    static let shared = AccountManager()

    @Published private(set) var accounts: [Account] = []
    @Published private(set) var activeAccountId: String?

    private static let accountsDefaultsKey = "com.ethosprotocol.accounts"
    private static let activeAccountDefaultsKey = "com.ethosprotocol.active_account_id"

    private init() {
        accounts = Self.loadAccounts()
        activeAccountId = UserDefaults.standard.string(forKey: Self.activeAccountDefaultsKey)
    }

    /// Saves the *currently signed-in* session (the token already in
    /// KeychainService's active slot) into the roster under `label`, so it
    /// can be switched back to later without re-authenticating. Call this
    /// right after a successful sign-in if the user wants to keep multiple
    /// accounts available.
    @discardableResult
    func saveCurrentSessionAsAccount(label: String) -> Account? {
        guard let token = KeychainService.shared.loadToken() else { return nil }
        let expiresAt = KeychainService.shared.loadTokenExpiry()
        let account = Account(id: UUID().uuidString, label: label, addedAt: Date())
        KeychainService.shared.saveToken(token, expiresAt: expiresAt, accountId: account.id)
        accounts.append(account)
        persistAccounts()
        activeAccountId = account.id
        UserDefaults.standard.set(account.id, forKey: Self.activeAccountDefaultsKey)
        return account
    }

    /// Switches the active session to `accountId`. Archives the outgoing
    /// active token (if the outgoing account is tracked in the roster) into
    /// its own scoped slot first, so it isn't lost, then loads the target
    /// account's token into the active slot.
    ///
    /// Returns `false` (and leaves the active session unchanged) if
    /// `accountId` isn't in the roster or has no saved token — the caller
    /// should fall back to prompting the user to sign in again for that
    /// account rather than treating this as a silent sign-out.
    @discardableResult
    func switchTo(_ accountId: String) -> Bool {
        guard accounts.contains(where: { $0.id == accountId }) else { return false }
        guard let targetToken = KeychainService.shared.loadToken(accountId: accountId) else { return false }
        let targetExpiry = KeychainService.shared.loadTokenExpiry(accountId: accountId)

        if let outgoingId = activeAccountId,
           let outgoingToken = KeychainService.shared.loadToken() {
            let outgoingExpiry = KeychainService.shared.loadTokenExpiry()
            KeychainService.shared.saveToken(outgoingToken, expiresAt: outgoingExpiry, accountId: outgoingId)
        }

        // #783: OfflineCache is keyed by URL only, not by account. Without this, a cached
        // `/vaults` response from the previous account would be served if the new account
        // is offline. Clear it whenever the active account actually changes.
        //
        // #944: VaultTagStore, VaultActionLog, VaultMergeStore, DuplicateVaultLogger, and
        // NotificationDeliveryLog are all keyed globally (by vault ID, not account ID), so
        // the outgoing account's tags/history/merge decisions would otherwise still be
        // readable by the incoming account for any vault ID they happen to share. Clear
        // all five on every actual account change, same trigger as OfflineCache above.
        if activeAccountId != accountId {
            OfflineCache.shared.clearAll()
            VaultTagStore.clearAll()
            VaultActionLog.clearAll()
            VaultMergeStore.clearAll()
            DuplicateVaultLogger.shared.clearEvents()
            NotificationDeliveryLog.shared.clear()
        }

        KeychainService.shared.saveToken(targetToken, expiresAt: targetExpiry)
        activeAccountId = accountId
        UserDefaults.standard.set(accountId, forKey: Self.activeAccountDefaultsKey)
        return true
    }

    /// Removes an account from the roster and deletes its saved credentials,
    /// after first signing out that account's server session (#785). The local
    /// entry and token are kept if the revoke fails, so the user can retry. The
    /// error is thrown so the caller can show it. If the server already rejected
    /// the token (401), the session is gone and removal proceeds locally.
    /// Does not touch the active session even if `accountId` is currently
    /// active — call `switchTo` another account (or sign out) first.
    func removeAccount(_ accountId: String, api: APIClient = .shared) async throws {
        if let token = KeychainService.shared.loadToken(accountId: accountId) {
            do {
                try await api.revokeSession(bearerToken: token)
            } catch APIError.unauthorized {
                // Already signed out server-side; nothing left to revoke.
            }
        }
        KeychainService.shared.deleteToken(accountId: accountId)
        accounts.removeAll { $0.id == accountId }
        persistAccounts()
        if activeAccountId == accountId {
            activeAccountId = nil
            UserDefaults.standard.removeObject(forKey: Self.activeAccountDefaultsKey)
            // #944: the removed account was the active one, so its locally-stored vault
            // tags/history/merge decisions/dedup log/notification history are now orphaned
            // on-device — clear them rather than leaving them for whichever account signs
            // in next.
            OfflineCache.shared.clearAll()
            VaultTagStore.clearAll()
            VaultActionLog.clearAll()
            VaultMergeStore.clearAll()
            DuplicateVaultLogger.shared.clearEvents()
            NotificationDeliveryLog.shared.clear()
        }
    }

    private func persistAccounts() {
        if let data = try? JSONEncoder().encode(accounts) {
            UserDefaults.standard.set(data, forKey: Self.accountsDefaultsKey)
        }
    }

    private static func loadAccounts() -> [Account] {
        guard let data = UserDefaults.standard.data(forKey: accountsDefaultsKey),
              let decoded = try? JSONDecoder().decode([Account].self, from: data)
        else { return [] }
        return decoded
    }
}
