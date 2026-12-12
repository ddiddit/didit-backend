package com.didit.adapter.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "apple-user-transfer", name = ["command"], havingValue = "false", matchIfMissing = true)
class SchedulingConfig
