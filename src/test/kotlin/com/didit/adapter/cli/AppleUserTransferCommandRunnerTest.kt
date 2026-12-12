package com.didit.adapter.cli

import com.didit.application.auth.AppleUserTransferGenerationReport
import com.didit.application.auth.AppleUserTransferService
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.context.ConfigurableApplicationContext

@ExtendWith(MockitoExtension::class)
class AppleUserTransferCommandRunnerTest {
    @Mock
    lateinit var transferService: AppleUserTransferService

    @Mock
    lateinit var applicationContext: ConfigurableApplicationContext

    @Test
    fun `일회성 명령 인자로 Apple 사용자 이전을 실행하고 종료한다`() {
        whenever(transferService.generateTransferIds(any()))
            .thenReturn(
                AppleUserTransferGenerationReport(
                    totalCount = 28,
                    generatedCount = 28,
                    skippedCount = 0,
                    failedSocialIdentityIds = emptyList(),
                ),
            )
        val arguments =
            DefaultApplicationArguments(
                "--apple-user-transfer.client-id=com.swyp.didit",
                "--apple-user-transfer.target-team-id=TLHTCVNS92",
                "--apple-user-transfer.expected-user-count=28",
            )

        runner().run(arguments)

        verify(transferService).generateTransferIds(
            org.mockito.kotlin.check {
                org.assertj.core.api.Assertions
                    .assertThat(it.migrationClientId)
                    .isEqualTo("com.swyp.didit")
                org.assertj.core.api.Assertions
                    .assertThat(it.targetTeamId)
                    .isEqualTo("TLHTCVNS92")
                org.assertj.core.api.Assertions
                    .assertThat(it.expectedUserCount)
                    .isEqualTo(28)
            },
        )
        verify(applicationContext).close()
    }

    @Test
    fun `필수 명령 인자가 없으면 Apple 요청 전에 중단한다`() {
        val arguments = DefaultApplicationArguments("--apple-user-transfer.target-team-id=TLHTCVNS92")

        assertThatThrownBy { runner().run(arguments) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("client-id")
        verify(transferService, org.mockito.kotlin.never()).generateTransferIds(any())
        verify(applicationContext, org.mockito.kotlin.never()).close()
    }

    private fun runner() = AppleUserTransferCommandRunner(transferService, applicationContext)
}
