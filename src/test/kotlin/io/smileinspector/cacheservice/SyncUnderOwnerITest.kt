package io.smileinspector.cacheservice

import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.smileinspector.cacheservice.auth.SyncCredentialsProvider
import io.smileinspector.cacheservice.dto.AuthTokenDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.repository.UserTokensRepository
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import io.smileinspector.cacheservice.sync.AsyncCaseSynchronizationManager
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SyncUnderOwnerITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    @Test
    fun findNextCaseAndSyncLeavesCaseNotSyncWhenNoCredentialsExist() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18170
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8170, schedulingEnabled = false) }
            application(Application::module)
            startApplication()

            assertFalse(SyncCredentialsProvider.anyAvailable(), "precondition: no credentials of any kind must be stored")

            CasesRepository.upsert(CaseRecord("noCreds", "n", null, CaseSyncStatus.NOTSYNC))

            AsyncCaseSynchronizationManager.findNextCaseAndSync()

            assertEquals(CaseSyncStatus.NOTSYNC, CasesRepository.findByCode("noCreds")?.status)
        }
    }

    @Test
    fun syncUsesOwnerTokenForOwnedCase() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18171
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8171, schedulingEnabled = false) }
            application(Application::module)
            startApplication()

            UserTokensRepository.upsert(
                "owner-x",
                AuthTokenDto("owner-access", "owner-refresh", System.currentTimeMillis() + 600_000)
            )
            CasesRepository.upsert(
                CaseRecord("ownedSync", "n", null, CaseSyncStatus.NOTSYNC, ownerUserUid = "owner-x")
            )

            AsyncCaseSynchronizationManager.findNextCaseAndSync()

            val status = CasesRepository.findByCode("ownedSync")?.status
            assertEquals(CaseSyncStatus.INSYNC, status)
            assertEquals("Bearer owner-access", stub.lastAuthorizationHeader)
        }
    }

    @Test
    fun syncKeepsOriginalCredentialsEvenIfOwnerChangesMidOperation() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18172
        val stub = RemoteCaseApiStub(port = remotePort, diffDeleteRemoteKeys = listOf("obsolete/file.bin"))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8172, schedulingEnabled = false) }
            application(Application::module)
            startApplication()

            UserTokensRepository.upsert(
                "owner-x",
                AuthTokenDto("owner-access", "owner-refresh", System.currentTimeMillis() + 600_000)
            )
            UserTokensRepository.upsert(
                "owner-hijack",
                AuthTokenDto("hijack-access", "hijack-refresh", System.currentTimeMillis() + 600_000)
            )
            val caseId = "raceCase"
            CasesRepository.upsert(CaseRecord(caseId, "n", null, CaseSyncStatus.NOTSYNC, ownerUserUid = "owner-x"))

            assertEquals(
                listOf(caseId),
                CasesRepository.findAllCasesForUI().map { it.caseId },
                "precondition: no other selectable case must exist besides the one under test"
            )

            val case = CasesRepository.findByCode(caseId)!!
            val creds = SyncCredentialsProvider.forCase(case)!!
            assertEquals("owner-x", creds.label)

            CasesRepository.setOwner(caseId, "owner-hijack")

            AsyncCaseSynchronizationManager.syncCaseUnderLock(caseId, creds)

            assertEquals(CaseSyncStatus.INSYNC, CasesRepository.findByCode(caseId)?.status)
            assertEquals("Bearer owner-access", stub.startSyncAuthorizationHeader)
            assertEquals("Bearer owner-access", stub.stopSyncAuthorizationHeader)
        }
    }

    @Test
    fun caseOwnedByDeadUserUidIsNeverSyncedUnderGlobalSlot() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18173
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8173, schedulingEnabled = false) }
            application(Application::module)
            startApplication()

            UserTokensRepository.upsert(
                "dead-owner",
                AuthTokenDto("dead-access", "dead-refresh", System.currentTimeMillis() - 1)
            )
            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val caseId = "deadOwnerCase"
            CasesRepository.upsert(CaseRecord(caseId, "n", null, CaseSyncStatus.NOTSYNC, ownerUserUid = "dead-owner"))

            val case = CasesRepository.findByCode(caseId)!!
            val creds = SyncCredentialsProvider.forCase(case)
            assertEquals("dead-owner", creds?.label, "an owned case must resolve to the owner's credentials, never the global slot")

            AsyncCaseSynchronizationManager.findNextCaseAndSync()
            assertEquals(CaseSyncStatus.ERROR, CasesRepository.findByCode(caseId)?.status)
            assertEquals("dead-access", UserTokensRepository.get("dead-owner")?.accessToken, "a refresh failure must not discard the owner's stored tokens")

            AsyncCaseSynchronizationManager.findNextCaseAndSync()

            assertEquals(CaseSyncStatus.ERROR, CasesRepository.findByCode(caseId)?.status, "the case must keep waiting for its owner, not fall back to the global slot")
        }
    }

    @Test
    fun caseOwnedByDeadUserUidSyncsOnceOwnerLogsInAgain() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18174
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8174, schedulingEnabled = false) }
            application(Application::module)
            startApplication()

            UserTokensRepository.upsert(
                "returning-owner",
                AuthTokenDto("dead-access", "dead-refresh", System.currentTimeMillis() - 1)
            )
            val caseId = "returningOwnerCase"
            CasesRepository.upsert(CaseRecord(caseId, "n", null, CaseSyncStatus.NOTSYNC, ownerUserUid = "returning-owner"))

            AsyncCaseSynchronizationManager.findNextCaseAndSync()
            assertEquals(CaseSyncStatus.ERROR, CasesRepository.findByCode(caseId)?.status)

            UserTokensRepository.upsert(
                "returning-owner",
                AuthTokenDto("fresh-access", "fresh-refresh", System.currentTimeMillis() + 600_000)
            )

            AsyncCaseSynchronizationManager.findNextCaseAndSync()

            assertEquals(CaseSyncStatus.INSYNC, CasesRepository.findByCode(caseId)?.status)
            assertEquals("Bearer fresh-access", stub.lastAuthorizationHeader)
        }
    }
}
