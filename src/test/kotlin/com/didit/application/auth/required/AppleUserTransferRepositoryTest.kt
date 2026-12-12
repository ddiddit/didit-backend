package com.didit.application.auth.required

import com.didit.domain.auth.AppleUserTransfer
import com.didit.domain.auth.Provider
import com.didit.domain.auth.SocialIdentity
import com.didit.support.RepositoryTestSupport
import com.didit.support.UserFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class AppleUserTransferRepositoryTest : RepositoryTestSupport() {
    @Autowired
    lateinit var userRepository: UserRepository

    @Autowired
    lateinit var identityRepository: SocialIdentityRepository

    @Autowired
    lateinit var transferRepository: AppleUserTransferRepository

    @Test
    fun `활성 Apple 사용자의 식별자만 이전 대상으로 조회한다`() {
        val activeAppleUser = userRepository.save(UserFixture.create(Provider.APPLE, "active-apple-user"))
        val deletedAppleUser =
            userRepository.save(
                UserFixture.create(Provider.APPLE, "deleted-apple-user").apply { withdraw() },
            )
        val activeKakaoUser = userRepository.save(UserFixture.create(Provider.KAKAO, "active-kakao-user"))
        identityRepository.save(SocialIdentity.create(activeAppleUser.id, Provider.APPLE, "active-apple-user"))
        identityRepository.save(SocialIdentity.create(deletedAppleUser.id, Provider.APPLE, "deleted-apple-user"))
        identityRepository.save(SocialIdentity.create(activeKakaoUser.id, Provider.KAKAO, "active-kakao-user"))

        val identities = identityRepository.findAllActiveByProvider(Provider.APPLE)

        assertThat(identities).extracting<String> { it.providerId }.containsExactly("active-apple-user")
    }

    @Test
    fun `생성한 이전 ID를 사용자 식별자 기준으로 다시 조회한다`() {
        val appleUser = userRepository.save(UserFixture.create(Provider.APPLE, "source-apple-user"))
        val identity = identityRepository.save(SocialIdentity.create(appleUser.id, Provider.APPLE, "source-apple-user"))
        transferRepository.save(
            AppleUserTransfer.create(
                socialIdentityId = identity.id,
                sourceProviderId = identity.providerId,
                targetTeamId = "TLHTCVNS92",
                transferId = "apple-transfer-id",
            ),
        )

        val transfers = transferRepository.findAllBySocialIdentityIdIn(listOf(identity.id))

        assertThat(transfers).hasSize(1)
        assertThat(transfers[0].sourceProviderId).isEqualTo("source-apple-user")
        assertThat(transfers[0].targetTeamId).isEqualTo("TLHTCVNS92")
        assertThat(transfers[0].transferId).isEqualTo("apple-transfer-id")
    }
}
