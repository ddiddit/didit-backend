package com.didit.application.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AppleUserTransferMigrationTest {
    @Test
    fun `이전 ID는 소셜 식별자가 삭제되면 함께 삭제된다`() {
        val migration =
            requireNotNull(javaClass.getResource("/db/migration/V60__create_apple_user_transfers.sql")).readText()

        assertThat(migration)
            .contains("FOREIGN KEY (social_identity_id) REFERENCES social_identities (id) ON DELETE CASCADE")
    }
}
