package app.telemote.core

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/** Ported from RemoteCoreTests/DeviceRepositoryIdentityTests.swift. */
class DeviceRepositoryIdentityTest {
    private val credentials = InMemoryCredentialStore()
    private val identities = RecordingIdentityIndex()

    /**
     * The saved list is lost but the secrets and identities are not: a new repository over an empty
     * list, with the same credentials and identities. On iOS that is a reinstall (the Keychain stays);
     * on Android a reinstall erases everything, so this covers a list lost while the app runs.
     */
    @Nested
    inner class AfterTheListIsLost {
        @Test
        fun theTVGetsItsIdBack() = runTest {
            val paired = pair(foundSamsung(), freshRepository())
            val writes = identities.writes

            val found = foundSamsung(host = "192.168.1.44")
            assertNotEquals(paired.id, found.id)
            assertEquals(paired.id, freshRepository().rememberedId(found))
            assertEquals(writes, identities.writes)
        }

        @Test
        fun aMacAddressAloneFindsTheTV() = runTest {
            val lg = TVDevice(
                tvProtocol = TVProtocol.LgWebOs,
                name = "LG",
                host = "192.168.1.21",
                macAddress = IDENTITY_MAC,
            )
            val paired = pair(lg, freshRepository())

            val found = lg.copy(id = DeviceId.random(), host = "192.168.1.50")
            assertEquals(paired.id, freshRepository().rememberedId(found))
        }

        @Test
        fun anotherTVIsNeverTakenForIt() = runTest {
            pair(foundSamsung(), freshRepository())
            val repository = freshRepository()

            val otherProtocol = foundSamsung().copy(tvProtocol = TVProtocol.LgWebOs)
            val sameAddressOnly = TVDevice(
                tvProtocol = TVProtocol.SamsungTizen,
                name = "Samsung",
                host = "192.168.1.20",
            )
            val otherTV = foundSamsung(uuid = "uuid:1111", mac = MacAddress.parse("AA:BB:CC:DD:EE:02"))
            for (device in listOf(otherProtocol, sameAddressOnly, otherTV)) {
                assertNull(repository.rememberedId(device))
            }
        }

        @Test
        fun aTVTheUserRemovedIsForgotten() = runTest {
            val repository = freshRepository()
            val paired = pair(foundSamsung(), repository)
            repository.remove(paired.id)

            assertEquals(emptyList(), identities.identities())
            assertNull(freshRepository().rememberedId(foundSamsung()))
        }

        @Test
        fun aTVWhoseSecretsAreGoneIsNotRemembered() = runTest {
            val paired = pair(foundSamsung(), freshRepository())
            credentials.setCredentials(null, paired.id)

            assertNull(freshRepository().rememberedId(foundSamsung()))
            // The lookup forgets nothing: only the user's removal does.
            assertEquals(listOf(paired.id), identities.identities().map { it.id })
        }

        @Test
        fun aSavedTVsIdIsNeverGivenAgain() = runTest {
            val repository = freshRepository()
            pair(foundSamsung(), repository)

            // The same TV while it is saved: discovery already gives it the saved TV's id.
            assertNull(repository.rememberedId(foundSamsung(host = "192.168.1.44")))
            // Another TV with the saved TV's uuid but its own MAC address is not the saved TV.
            assertNull(repository.rememberedId(foundSamsung(mac = MacAddress.parse("AA:BB:CC:DD:EE:02"))))
        }

        @Test
        fun theNewestTVWithSecretsWins() = runTest {
            val found = foundSamsung()
            val keys = DeviceIdentity.keys(found)
            val older = DeviceId("older")
            val newer = DeviceId("newer")
            val newest = DeviceId("newest")
            for ((id, millis) in listOf(older to 100_000L, newer to 200_000L, newest to 300_000L)) {
                identities.save(DeviceIdentity(id, keys, millis))
            }
            for (id in listOf(older, newer)) {
                credentials.setCredentials(DeviceCredentials(token = "test-token"), id)
            }

            assertEquals(newer, freshRepository().rememberedId(found))
        }

        @Test
        fun aTVBeingRemovedIsNeverRemembered() = runTest {
            val flaky = FlakyCredentialStore()
            val repository = DeviceRepository(InMemoryDeviceStore(), flaky, identities)
            val paired = foundSamsung()
            flaky.setCredentials(DeviceCredentials(token = "test-token"), paired.id)
            repository.save(paired)
            flaky.setFailures(deletes = true, reads = false)
            repository.remove(paired.id)
            assertEquals(listOf(paired.id), repository.saved.value.pendingRemovals)

            assertNull(repository.rememberedId(foundSamsung()))
        }

        @Test
        fun aSecretThatCannotBeReadIsReported() = runTest {
            val flaky = FlakyCredentialStore()
            val before = DeviceRepository(InMemoryDeviceStore(), flaky, identities)
            val paired = foundSamsung()
            flaky.setCredentials(DeviceCredentials(token = "test-token"), paired.id)
            before.save(paired)
            flaky.setFailures(deletes = false, reads = true)

            val after = DeviceRepository(InMemoryDeviceStore(), flaky, identities)
            assertFailsWith<StoreFailure> { after.rememberedId(foundSamsung()) }
        }
    }

    @Nested
    inner class KeepingIdentities {
        @Test
        fun aTVSavedBeforeIdentitiesGetsOneAtLaunch() = runTest {
            val tv = foundSamsung()
            val store = InMemoryDeviceStore(SavedDevices(listOf(tv)))
            val repository = repository(store)
            repository.load()
            val kept = identities.identities()
            assertEquals(listOf(tv.id), kept.map { it.id })
            assertEquals(DeviceIdentity.keys(tv), kept.firstOrNull()?.keys)

            // Nothing changed: later loads, here or at the next launch, write nothing more.
            repository.load()
            repository(store).load()
            assertEquals(1, identities.writes)
        }

        @Test
        fun aFailingIndexNeverFailsAChangeAndIsCaughtUp() = runTest {
            identities.fails = true
            val repository = repository(InMemoryDeviceStore())
            val saved = repository.save(foundSamsung())
            assertEquals(saved.id, repository.refresh(saved)?.id)
            repository.load()

            identities.fails = false
            repository.load()
            assertEquals(listOf(saved.id), identities.identities().map { it.id })
        }

        @Test
        fun aNewIdForTheSameTVTakesItsIdentity() = runTest {
            val repository = repository(InMemoryDeviceStore())
            repository.save(foundSamsung())
            val again = repository.save(foundSamsung(host = "192.168.1.44"))
            assertEquals(listOf(again.id), repository.saved.value.devices.map { it.id })

            assertEquals(listOf(again.id), identities.identities().map { it.id })
        }

        @Test
        fun refreshingAddsWhatTheTVReported() = runTest {
            val repository = repository(InMemoryDeviceStore())
            val lg = TVDevice(
                tvProtocol = TVProtocol.LgWebOs,
                name = "LG",
                host = "192.168.1.21",
                hardwareIds = setOf("uuid:lg-1"),
            )
            val reported = repository.save(lg).copy(macAddress = IDENTITY_MAC)
            repository.refresh(reported)

            val kept = identities.identities().firstOrNull()
            assertEquals(DeviceIdentity.keys(reported), kept?.keys)
            assertEquals(2, kept?.keys?.size)
        }

        @Test
        fun removingEveryTVForgetsEveryIdentity() = runTest {
            val repository = repository(InMemoryDeviceStore())
            repository.save(foundSamsung())
            val earlier = foundSamsung(uuid = "uuid:2222", mac = null)
            identities.save(DeviceIdentity(DeviceId("earlier"), DeviceIdentity.keys(earlier), updatedEpochMillis = 0))

            repository.removeAll()
            assertEquals(emptyList(), identities.identities())
        }

        private fun repository(store: InMemoryDeviceStore) =
            DeviceRepository(store, InMemoryCredentialStore(), identities)
    }

    /** A repository over a new, empty list, with the secrets and identities that survived. */
    private fun freshRepository() = DeviceRepository(InMemoryDeviceStore(), credentials, identities)

    /** Pairs [device] as the app does: the adapter stores its credentials, then the TV is saved. */
    private suspend fun pair(device: TVDevice, repository: DeviceRepository): TVDevice {
        credentials.setCredentials(DeviceCredentials(token = "test-token"), device.id)
        return repository.save(device)
    }
}
