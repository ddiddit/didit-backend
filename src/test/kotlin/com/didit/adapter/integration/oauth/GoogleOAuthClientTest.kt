package com.didit.adapter.integration.oauth

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.didit.application.auth.exception.OAuthUserInfoFailedException
import com.didit.domain.auth.SocialCredentialType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import java.net.SocketTimeoutException
import java.time.Instant

class GoogleOAuthClientTest {
    @Test
    fun `Google OAuth 설정값을 Spring 생성자에 주입한다`() {
        AnnotationConfigApplicationContext().use { context ->
            context.environment.propertySources.addFirst(
                MapPropertySource(
                    "googleOAuthTestProperties",
                    mapOf(
                        "oauth.google.token-info-url" to TOKEN_INFO_URL,
                        "oauth.google.allowed-client-ids" to "web-client-id",
                    ),
                ),
            )
            context.beanFactory.registerSingleton("restClient", RestClient.create())
            context.register(GoogleOAuthClient::class.java)

            context.refresh()

            assertThat(context.getBean(GoogleOAuthClient::class.java)).isNotNull
        }
    }

    @Test
    fun `Google ID 토큰의 발급자 대상 만료시간을 검증한다`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val client = GoogleOAuthClient(builder.build(), TOKEN_INFO_URL, "web-client-id,ios-client-id")
        server
            .expect(requestTo("$TOKEN_INFO_URL?id_token=id-token"))
            .andRespond(
                withSuccess(
                    tokenInfoJson(audience = "web-client-id"),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val result = client.getUserInfo(SocialCredentialType.ID_TOKEN, "id-token")

        assertThat(result.providerId).isEqualTo("google-user-id")
        assertThat(result.email).isEqualTo("member@example.com")
        server.verify()
    }

    @Test
    fun `허용되지 않은 Google Client ID 토큰은 거부한다`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val client = GoogleOAuthClient(builder.build(), TOKEN_INFO_URL, "web-client-id")
        server
            .expect(requestTo("$TOKEN_INFO_URL?id_token=id-token"))
            .andRespond(withSuccess(tokenInfoJson(audience = "attacker-client-id"), MediaType.APPLICATION_JSON))

        val appender = googleOAuthLogAppender()
        try {
            assertThatThrownBy { client.getUserInfo(SocialCredentialType.ID_TOKEN, "id-token") }
                .isInstanceOf(OAuthUserInfoFailedException::class.java)
        } finally {
            detach(appender)
        }

        assertThat(appender.events)
            .anyMatch {
                it.contains("reason=TOKEN_VALIDATION_FAILED") &&
                    it.contains("issuerValid=true") &&
                    it.contains("audienceValid=false") &&
                    it.contains("expirationValid=true") &&
                    it.contains("tokenAudience=attacker-client-id")
            }
        assertThat(appender.loggingEvents).allMatch { it.level == Level.INFO }
        assertThat(appender.containsSensitiveValue("id-token")).isFalse()
        assertThat(appender.containsSensitiveValue("member@example.com")).isFalse()
        assertThat(appender.containsSensitiveValue("google-user-id")).isFalse()
    }

    @Test
    fun `Google tokeninfo 조회 실패는 ID 토큰 없이 HTTP 진단 정보를 기록한다`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val client = GoogleOAuthClient(builder.build(), TOKEN_INFO_URL, "web-client-id")
        val idToken = "sensitive-google-id-token"
        server
            .expect(requestTo("$TOKEN_INFO_URL?id_token=$idToken"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED))

        val appender = googleOAuthLogAppender()
        try {
            assertThatThrownBy { client.getUserInfo(SocialCredentialType.ID_TOKEN, idToken) }
                .isInstanceOf(OAuthUserInfoFailedException::class.java)
        } finally {
            detach(appender)
        }

        assertThat(appender.events)
            .anyMatch {
                it.contains("reason=TOKEN_INFO_REQUEST_FAILED") &&
                    it.contains("exceptionType=") &&
                    it.contains("httpStatus=401")
            }
        assertThat(appender.loggingEvents).allMatch { it.level == Level.INFO }
        assertThat(appender.containsSensitiveValue(idToken)).isFalse()
    }

    @Test
    fun `Google tokeninfo 응답이 비어 있으면 ID 토큰 없이 원인을 기록한다`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val client = GoogleOAuthClient(builder.build(), TOKEN_INFO_URL, "web-client-id")
        val idToken = "sensitive-empty-response-token"
        server
            .expect(requestTo("$TOKEN_INFO_URL?id_token=$idToken"))
            .andRespond(withSuccess())

        val appender = googleOAuthLogAppender()
        try {
            assertThatThrownBy { client.getUserInfo(SocialCredentialType.ID_TOKEN, idToken) }
                .isInstanceOf(OAuthUserInfoFailedException::class.java)
        } finally {
            detach(appender)
        }

        assertThat(appender.events)
            .anyMatch { it.contains("reason=TOKEN_INFO_EMPTY_RESPONSE") }
        assertThat(appender.containsSensitiveValue(idToken)).isFalse()
    }

    @Test
    fun `Google tokeninfo 전송 실패는 원문 없이 최하위 원인 유형을 기록한다`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val client = GoogleOAuthClient(builder.build(), TOKEN_INFO_URL, "web-client-id")
        val idToken = "sensitive-timeout-token"
        server
            .expect(requestTo("$TOKEN_INFO_URL?id_token=$idToken"))
            .andRespond {
                throw ResourceAccessException(
                    "request failed for $idToken",
                    SocketTimeoutException("read timed out for $idToken"),
                )
            }

        val appender = googleOAuthLogAppender()
        try {
            assertThatThrownBy { client.getUserInfo(SocialCredentialType.ID_TOKEN, idToken) }
                .isInstanceOf(OAuthUserInfoFailedException::class.java)
        } finally {
            detach(appender)
        }

        assertThat(appender.events)
            .anyMatch {
                it.contains("reason=TOKEN_INFO_REQUEST_FAILED") &&
                    it.contains("exceptionType=ResourceAccessException") &&
                    it.contains("rootCauseType=SocketTimeoutException") &&
                    it.contains("httpStatus=unavailable")
            }
        assertThat(appender.loggingEvents).allMatch { it.level == Level.WARN }
        assertThat(appender.containsSensitiveValue(idToken)).isFalse()
    }

    private fun tokenInfoJson(audience: String) =
        """
        {
          "sub": "google-user-id",
          "email": "member@example.com",
          "aud": "$audience",
          "iss": "https://accounts.google.com",
          "exp": "${Instant.now().plusSeconds(300).epochSecond}"
        }
        """.trimIndent()

    private fun googleOAuthLogAppender(): CapturedLogAppender {
        val logger = logger()
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        val previousLevel = logger.level
        logger.level = Level.INFO
        logger.addAppender(appender)
        return CapturedLogAppender(appender, previousLevel)
    }

    private fun detach(captured: CapturedLogAppender) {
        logger().detachAppender(captured.appender)
        logger().level = captured.previousLevel
        captured.appender.stop()
    }

    private fun logger(): Logger = org.slf4j.LoggerFactory.getLogger(GoogleOAuthClient::class.java) as Logger

    private data class CapturedLogAppender(
        val appender: ListAppender<ILoggingEvent>,
        val previousLevel: Level?,
    ) {
        val loggingEvents: List<ILoggingEvent>
            get() = appender.list

        val events: List<String>
            get() = loggingEvents.map { it.formattedMessage }

        fun containsSensitiveValue(value: String): Boolean =
            loggingEvents.any { event ->
                sequenceOf(
                    event.formattedMessage,
                    event.argumentArray?.joinToString(),
                    event.throwableProxy?.message,
                    event.mdcPropertyMap.values.joinToString(),
                ).filterNotNull().any { it.contains(value) }
            }
    }

    companion object {
        private const val TOKEN_INFO_URL = "https://oauth2.googleapis.com/tokeninfo"
    }
}
