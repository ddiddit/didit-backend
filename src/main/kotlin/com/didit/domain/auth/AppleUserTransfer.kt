package com.didit.domain.auth

import com.didit.domain.shared.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.util.UUID

@Table(
    name = "apple_user_transfers",
    uniqueConstraints = [
        UniqueConstraint(columnNames = ["social_identity_id"]),
        UniqueConstraint(columnNames = ["transfer_id"]),
    ],
)
@Entity
class AppleUserTransfer(
    @Id
    @Column(columnDefinition = "BINARY(16)")
    val id: UUID = UUID.randomUUID(),
    @Column(name = "social_identity_id", nullable = false, columnDefinition = "BINARY(16)")
    val socialIdentityId: UUID,
    @Column(name = "source_provider_id", nullable = false)
    val sourceProviderId: String,
    @Column(name = "target_team_id", nullable = false, length = 32)
    val targetTeamId: String,
    @Column(name = "transfer_id", nullable = false)
    val transferId: String,
) : BaseEntity() {
    companion object {
        fun create(
            socialIdentityId: UUID,
            sourceProviderId: String,
            targetTeamId: String,
            transferId: String,
        ): AppleUserTransfer {
            require(sourceProviderId.isNotBlank())
            require(targetTeamId.isNotBlank())
            require(transferId.isNotBlank())
            return AppleUserTransfer(
                socialIdentityId = socialIdentityId,
                sourceProviderId = sourceProviderId,
                targetTeamId = targetTeamId,
                transferId = transferId,
            )
        }
    }
}
