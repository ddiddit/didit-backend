package com.didit.application.auth

import com.didit.application.auth.required.AppleUserMigrationClient
import com.didit.application.auth.required.AppleUserTransferRepository
import com.didit.application.auth.required.SocialIdentityRepository
import com.didit.domain.auth.AppleUserTransfer
import com.didit.domain.auth.Provider
import com.didit.domain.auth.SocialIdentity
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AppleUserTransferServiceTest {
    @Mock
    lateinit var identityRepository: SocialIdentityRepository

    @Mock
    lateinit var transferRepository: AppleUserTransferRepository

    @Mock
    lateinit var migrationClient: AppleUserMigrationClient

    @Test
    fun `기존 이전 ID는 건너뛰고 누락된 Apple 사용자만 생성해 저장한다`() {
        val existingIdentity = appleIdentity("existing-source-user")
        val missingIdentity = appleIdentity("missing-source-user")
        val existingTransfer =
            AppleUserTransfer.create(
                socialIdentityId = existingIdentity.id,
                sourceProviderId = existingIdentity.providerId,
                targetTeamId = TARGET_TEAM_ID,
                transferId = "existing-transfer-id",
            )
        whenever(identityRepository.findAllActiveByProvider(Provider.APPLE))
            .thenReturn(listOf(existingIdentity, missingIdentity))
        whenever(transferRepository.findAllBySocialIdentityIdIn(any())).thenReturn(listOf(existingTransfer))
        whenever(migrationClient.issueMigrationAccessToken(MIGRATION_CLIENT_ID)).thenReturn("migration-access-token")
        whenever(
            migrationClient.generateTransferId(
                "migration-access-token",
                MIGRATION_CLIENT_ID,
                "missing-source-user",
                TARGET_TEAM_ID,
            ),
        ).thenReturn("new-transfer-id")

        val report = service().generateTransferIds(command(expectedUserCount = 2))

        val savedTransfer = argumentCaptor<AppleUserTransfer>()
        verify(transferRepository).save(savedTransfer.capture())
        assertThat(savedTransfer.firstValue.socialIdentityId).isEqualTo(missingIdentity.id)
        assertThat(savedTransfer.firstValue.sourceProviderId).isEqualTo("missing-source-user")
        assertThat(savedTransfer.firstValue.transferId).isEqualTo("new-transfer-id")
        assertThat(report.totalCount).isEqualTo(2)
        assertThat(report.generatedCount).isEqualTo(1)
        assertThat(report.skippedCount).isEqualTo(1)
        assertThat(report.failedSocialIdentityIds).isEmpty()
        verify(migrationClient).issueMigrationAccessToken(MIGRATION_CLIENT_ID)
        verify(migrationClient, never())
            .generateTransferId("migration-access-token", MIGRATION_CLIENT_ID, "existing-source-user", TARGET_TEAM_ID)
    }

    @Test
    fun `한 사용자의 이전 ID 생성이 실패해도 나머지 사용자를 계속 처리한다`() {
        val failedIdentity = appleIdentity("failed-source-user")
        val successfulIdentity = appleIdentity("successful-source-user")
        whenever(identityRepository.findAllActiveByProvider(Provider.APPLE))
            .thenReturn(listOf(failedIdentity, successfulIdentity))
        whenever(transferRepository.findAllBySocialIdentityIdIn(any())).thenReturn(emptyList())
        whenever(migrationClient.issueMigrationAccessToken(MIGRATION_CLIENT_ID)).thenReturn("migration-access-token")
        whenever(
            migrationClient.generateTransferId(
                "migration-access-token",
                MIGRATION_CLIENT_ID,
                "failed-source-user",
                TARGET_TEAM_ID,
            ),
        ).thenThrow(IllegalStateException("apple migration failed"))
        whenever(
            migrationClient.generateTransferId(
                "migration-access-token",
                MIGRATION_CLIENT_ID,
                "successful-source-user",
                TARGET_TEAM_ID,
            ),
        ).thenReturn("successful-transfer-id")

        val report = service().generateTransferIds(command(expectedUserCount = 2))

        verify(transferRepository).save(any())
        assertThat(report.totalCount).isEqualTo(2)
        assertThat(report.generatedCount).isEqualTo(1)
        assertThat(report.skippedCount).isZero()
        assertThat(report.failedSocialIdentityIds).containsExactly(failedIdentity.id)
        verify(migrationClient).issueMigrationAccessToken(MIGRATION_CLIENT_ID)
    }

    @Test
    fun `모든 Apple 사용자의 이전 ID가 이미 있으면 Apple에 요청하지 않는다`() {
        val identity = appleIdentity("existing-source-user")
        whenever(identityRepository.findAllActiveByProvider(Provider.APPLE)).thenReturn(listOf(identity))
        whenever(transferRepository.findAllBySocialIdentityIdIn(any()))
            .thenReturn(
                listOf(
                    AppleUserTransfer.create(
                        socialIdentityId = identity.id,
                        sourceProviderId = identity.providerId,
                        targetTeamId = TARGET_TEAM_ID,
                        transferId = "existing-transfer-id",
                    ),
                ),
            )

        val report = service().generateTransferIds(command(expectedUserCount = 1))

        assertThat(report.generatedCount).isZero()
        assertThat(report.skippedCount).isEqualTo(1)
        verify(migrationClient, never()).issueMigrationAccessToken(any())
        verify(migrationClient, never()).generateTransferId(any(), any(), any(), any())
    }

    @Test
    fun `다른 대상 팀용 이전 ID가 있으면 Apple에 요청하지 않고 중단한다`() {
        val identity = appleIdentity("existing-source-user")
        whenever(identityRepository.findAllActiveByProvider(Provider.APPLE)).thenReturn(listOf(identity))
        whenever(transferRepository.findAllBySocialIdentityIdIn(any()))
            .thenReturn(
                listOf(
                    AppleUserTransfer.create(
                        socialIdentityId = identity.id,
                        sourceProviderId = identity.providerId,
                        targetTeamId = "OTHERTEAM1",
                        transferId = "wrong-target-transfer-id",
                    ),
                ),
            )

        assertThatThrownBy { service().generateTransferIds(command(expectedUserCount = 1)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("target team")
        verify(migrationClient, never()).issueMigrationAccessToken(any())
        verify(migrationClient, never()).generateTransferId(any(), any(), any(), any())
    }

    @Test
    fun `활성 Apple 사용자 수가 실행 전 확정한 수와 다르면 중단한다`() {
        whenever(identityRepository.findAllActiveByProvider(Provider.APPLE))
            .thenReturn(listOf(appleIdentity("only-source-user")))

        assertThatThrownBy { service().generateTransferIds(command(expectedUserCount = 28)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("expected user count")
        verify(transferRepository, never()).findAllBySocialIdentityIdIn(any())
        verify(migrationClient, never()).issueMigrationAccessToken(any())
    }

    @Test
    fun `이전 ID 생성은 외부 트랜잭션을 중단한 상태에서 실행한다`() {
        val method =
            AppleUserTransferService::class.java.getDeclaredMethod(
                "generateTransferIds",
                AppleUserTransferGenerationCommand::class.java,
            )
        val transactional = method.getAnnotation(Transactional::class.java)

        assertThat(transactional).isNotNull
        assertThat(transactional.propagation).isEqualTo(Propagation.NOT_SUPPORTED)
    }

    private fun service() =
        AppleUserTransferService(
            identityRepository = identityRepository,
            transferRepository = transferRepository,
            migrationClient = migrationClient,
        )

    private fun command(expectedUserCount: Int) =
        AppleUserTransferGenerationCommand(
            migrationClientId = MIGRATION_CLIENT_ID,
            targetTeamId = TARGET_TEAM_ID,
            expectedUserCount = expectedUserCount,
        )

    private fun appleIdentity(providerId: String) =
        SocialIdentity.create(
            userId = UUID.randomUUID(),
            provider = Provider.APPLE,
            providerId = providerId,
        )

    companion object {
        private const val MIGRATION_CLIENT_ID = "com.swyp.didit"
        private const val TARGET_TEAM_ID = "TLHTCVNS92"
    }
}
