import XCTest
@testable import EthosProtocol

// MARK: - VaultNotificationPreferences Unit Tests

/// Tests for `VaultNotificationPreferences.load(for:)`, `save()`, and `delete(for:)`.
///
/// Each test uses a unique vault ID and cleans up in `tearDown` to avoid
/// cross-test pollution of `UserDefaults.standard`.
final class VaultNotificationPreferencesTests: XCTestCase {

    private var createdVaultIDs: [String] = []

    override func tearDown() {
        for vaultID in createdVaultIDs {
            VaultNotificationPreferences.delete(for: vaultID)
        }
        createdVaultIDs.removeAll()
        super.tearDown()
    }

    private func uniqueVaultID() -> String {
        "test-vault-\(UUID().uuidString)"
    }

    // MARK: - Unknown vault gets defaults

    /// Loading preferences for a vault that has never been saved must return
    /// the default `notificationDays` value of `[1]`.
    func test_load_unknownVault_returnsDefaults() {
        let vaultID = uniqueVaultID()
        let prefs = VaultNotificationPreferences.load(for: vaultID)

        XCTAssertEqual(prefs.vaultID, vaultID)
        XCTAssertEqual(prefs.notificationDays, [1])
    }

    // MARK: - Save and load round trip

    /// Saving preferences for a vault and then loading them must return the
    /// same values (round-trip through `UserDefaults`).
    func test_saveAndLoad_roundTrip() {
        let vaultID = uniqueVaultID()
        let original = VaultNotificationPreferences(vaultID: vaultID, notificationDays: [1, 3, 7])
        original.save()
        createdVaultIDs.append(vaultID)

        let loaded = VaultNotificationPreferences.load(for: vaultID)
        XCTAssertEqual(loaded.vaultID, original.vaultID)
        XCTAssertEqual(loaded.notificationDays, original.notificationDays)
    }

    /// Saving preferences with a single notification day and loading them
    /// back must preserve that single value.
    func test_saveAndLoad_singleDay() {
        let vaultID = uniqueVaultID()
        let original = VaultNotificationPreferences(vaultID: vaultID, notificationDays: [3])
        original.save()
        createdVaultIDs.append(vaultID)

        let loaded = VaultNotificationPreferences.load(for: vaultID)
        XCTAssertEqual(loaded.notificationDays, [3])
    }

    /// Saving preferences with all available notification days and loading
    /// them back must preserve all values.
    func test_saveAndLoad_allDays() {
        let vaultID = uniqueVaultID()
        let original = VaultNotificationPreferences(vaultID: vaultID, notificationDays: [1, 3, 7])
        original.save()
        createdVaultIDs.append(vaultID)

        let loaded = VaultNotificationPreferences.load(for: vaultID)
        XCTAssertEqual(loaded.notificationDays, [1, 3, 7])
    }

    // MARK: - Changing one vault leaves others unchanged

    /// Saving preferences for one vault must not affect the defaults of a
    /// different vault that has never been saved.
    func test_changingOneVault_leavesOtherVaultsUnchanged() {
        let vaultID1 = uniqueVaultID()
        let vaultID2 = uniqueVaultID()

        // Save custom preferences for vault 1.
        let prefs1 = VaultNotificationPreferences(vaultID: vaultID1, notificationDays: [3, 7])
        prefs1.save()
        createdVaultIDs.append(vaultID1)

        // Vault 2 has never been saved — it must still get the default.
        let prefs2 = VaultNotificationPreferences.load(for: vaultID2)
        XCTAssertEqual(prefs2.notificationDays, [1],
                       "An unsaved vault must still receive the default notification days")

        // Vault 1 must still have its custom values.
        let reloaded1 = VaultNotificationPreferences.load(for: vaultID1)
        XCTAssertEqual(reloaded1.notificationDays, [3, 7],
                       "Vault 1's preferences must be unchanged after loading vault 2")
    }

    /// Saving different preferences for two vaults must keep each vault's
    /// values independent of the other.
    func test_twoVaults_haveIndependentPreferences() {
        let vaultID1 = uniqueVaultID()
        let vaultID2 = uniqueVaultID()

        let prefs1 = VaultNotificationPreferences(vaultID: vaultID1, notificationDays: [1])
        let prefs2 = VaultNotificationPreferences(vaultID: vaultID2, notificationDays: [1, 3, 7])
        prefs1.save()
        prefs2.save()
        createdVaultIDs.append(vaultID1)
        createdVaultIDs.append(vaultID2)

        let loaded1 = VaultNotificationPreferences.load(for: vaultID1)
        let loaded2 = VaultNotificationPreferences.load(for: vaultID2)

        XCTAssertEqual(loaded1.notificationDays, [1])
        XCTAssertEqual(loaded2.notificationDays, [1, 3, 7])
    }

    /// Deleting one vault's preferences must not remove another vault's
    /// saved preferences.
    func test_deleteOneVault_leavesOtherVaultsUnchanged() {
        let vaultID1 = uniqueVaultID()
        let vaultID2 = uniqueVaultID()

        let prefs1 = VaultNotificationPreferences(vaultID: vaultID1, notificationDays: [1, 3])
        let prefs2 = VaultNotificationPreferences(vaultID: vaultID2, notificationDays: [7])
        prefs1.save()
        prefs2.save()
        createdVaultIDs.append(vaultID1)
        createdVaultIDs.append(vaultID2)

        VaultNotificationPreferences.delete(for: vaultID1)

        let loaded1 = VaultNotificationPreferences.load(for: vaultID1)
        XCTAssertEqual(loaded1.notificationDays, [1],
                       "Deleted vault must fall back to defaults")

        let loaded2 = VaultNotificationPreferences.load(for: vaultID2)
        XCTAssertEqual(loaded2.notificationDays, [7],
                       "Undeleted vault must keep its saved preferences")
    }
}
