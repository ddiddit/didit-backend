package com.didit.adapter.cli

import com.didit.application.auth.AppleUserTransferGenerationCommand
import com.didit.application.auth.AppleUserTransferService
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.stereotype.Component

@Component
@ConditionalOnProperty(prefix = "apple-user-transfer", name = ["command"], havingValue = "true")
class AppleUserTransferCommandRunner(
    private val transferService: AppleUserTransferService,
    private val applicationContext: ConfigurableApplicationContext,
) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        val command =
            AppleUserTransferGenerationCommand(
                migrationClientId = args.requiredSingleOption("apple-user-transfer.client-id"),
                targetTeamId = args.requiredSingleOption("apple-user-transfer.target-team-id"),
                expectedUserCount =
                    args
                        .requiredSingleOption("apple-user-transfer.expected-user-count")
                        .toIntOrNull()
                        ?.takeIf { it > 0 }
                        ?: throw IllegalArgumentException("apple-user-transfer.expected-user-count must be positive"),
            )
        val report = transferService.generateTransferIds(command)

        logger.info(
            "Apple 사용자 이전 ID 생성 완료 - totalCount={} generatedCount={} skippedCount={} failedCount={}",
            report.totalCount,
            report.generatedCount,
            report.skippedCount,
            report.failedSocialIdentityIds.size,
        )
        check(report.failedSocialIdentityIds.isEmpty()) {
            "Apple user transfer completed with ${report.failedSocialIdentityIds.size} failures"
        }
        applicationContext.close()
    }

    private fun ApplicationArguments.requiredSingleOption(name: String): String =
        getOptionValues(name)
            ?.singleOrNull()
            ?.takeIf(String::isNotBlank)
            ?: throw IllegalArgumentException("--$name must be provided exactly once")

    companion object {
        private val logger = LoggerFactory.getLogger(AppleUserTransferCommandRunner::class.java)
    }
}
