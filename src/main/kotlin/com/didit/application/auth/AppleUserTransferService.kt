package com.didit.application.auth

import com.didit.application.auth.required.AppleUserMigrationClient
import com.didit.application.auth.required.AppleUserTransferRepository
import com.didit.application.auth.required.SocialIdentityRepository
import com.didit.domain.auth.AppleUserTransfer
import com.didit.domain.auth.Provider
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class AppleUserTransferService(
    private val identityRepository: SocialIdentityRepository,
    private val transferRepository: AppleUserTransferRepository,
    private val migrationClient: AppleUserMigrationClient,
) {
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun generateTransferIds(command: AppleUserTransferGenerationCommand): AppleUserTransferGenerationReport {
        require(command.migrationClientId.isNotBlank()) { "Apple migration client ID must be provided" }
        require(command.targetTeamId.isNotBlank()) { "Apple transfer target team ID must be provided" }
        require(command.expectedUserCount > 0) { "Apple transfer expected user count must be positive" }

        val identities = identityRepository.findAllActiveByProvider(Provider.APPLE)
        check(identities.size == command.expectedUserCount) {
            "Active Apple user count does not match the expected user count"
        }
        val existingTransfers = transferRepository.findAllBySocialIdentityIdIn(identities.map { it.id })
        check(existingTransfers.all { it.targetTeamId == command.targetTeamId }) {
            "Existing Apple transfer ID has a different target team"
        }
        val existingIdentityIds =
            existingTransfers.mapTo(mutableSetOf()) { it.socialIdentityId }
        val failedIdentityIds = mutableListOf<UUID>()
        val pendingIdentities = identities.filterNot { it.id in existingIdentityIds }
        if (pendingIdentities.isEmpty()) {
            return AppleUserTransferGenerationReport(
                totalCount = identities.size,
                generatedCount = 0,
                skippedCount = existingIdentityIds.size,
                failedSocialIdentityIds = emptyList(),
            )
        }
        val accessToken = migrationClient.issueMigrationAccessToken(command.migrationClientId)

        pendingIdentities.forEach { identity ->
            runCatching {
                val transferId =
                    migrationClient.generateTransferId(
                        accessToken,
                        command.migrationClientId,
                        identity.providerId,
                        command.targetTeamId,
                    )
                transferRepository.save(
                    AppleUserTransfer.create(
                        socialIdentityId = identity.id,
                        sourceProviderId = identity.providerId,
                        targetTeamId = command.targetTeamId,
                        transferId = transferId,
                    ),
                )
            }.onFailure { exception ->
                failedIdentityIds += identity.id
                logger.warn(
                    "Apple 사용자 이전 ID 생성 실패 - socialIdentityId={} exceptionType={}",
                    identity.id,
                    exception.javaClass.simpleName,
                )
            }
        }

        return AppleUserTransferGenerationReport(
            totalCount = identities.size,
            generatedCount = pendingIdentities.size - failedIdentityIds.size,
            skippedCount = existingIdentityIds.size,
            failedSocialIdentityIds = failedIdentityIds,
        )
    }

    companion object {
        private val logger = LoggerFactory.getLogger(AppleUserTransferService::class.java)
    }
}

data class AppleUserTransferGenerationCommand(
    val migrationClientId: String,
    val targetTeamId: String,
    val expectedUserCount: Int,
)

data class AppleUserTransferGenerationReport(
    val totalCount: Int,
    val generatedCount: Int,
    val skippedCount: Int,
    val failedSocialIdentityIds: List<UUID>,
)
