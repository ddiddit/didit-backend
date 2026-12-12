package com.didit.application.auth.required

import com.didit.domain.auth.Provider
import com.didit.domain.auth.SocialIdentity
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.util.UUID

interface SocialIdentityRepository : Repository<SocialIdentity, UUID> {
    fun save(identity: SocialIdentity): SocialIdentity

    fun delete(identity: SocialIdentity)

    fun deleteAllByUserId(userId: UUID)

    fun findAllByUserId(userId: UUID): List<SocialIdentity>

    @Query(
        """
        SELECT identity
        FROM SocialIdentity identity, User user
        WHERE identity.userId = user.id
          AND identity.provider = :provider
          AND user.deletedAt IS NULL
        ORDER BY identity.createdAt ASC
        """,
    )
    fun findAllActiveByProvider(
        @Param("provider") provider: Provider,
    ): List<SocialIdentity>

    fun findByProviderAndProviderId(
        provider: Provider,
        providerId: String,
    ): SocialIdentity?
}
