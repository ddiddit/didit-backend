package com.didit.adapter.integration.oauth

import com.didit.application.auth.dto.UserInfo
import com.didit.application.auth.exception.InvalidSocialCredentialTypeException
import com.didit.application.auth.exception.OAuthUserInfoFailedException
import com.didit.application.auth.required.OAuthClient
import com.didit.domain.auth.SocialCredentialType
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.client.body
import org.springframework.web.util.UriComponentsBuilder
import java.time.Instant

@Component
class GoogleOAuthClient(
    private val restClient: RestClient,
    @param:Value("\${oauth.google.token-info-url}") private val tokenInfoUrl: String,
    @param:Value("\${oauth.google.allowed-client-ids:}") private val allowedClientIdsConfig: String,
) : OAuthClient {
    companion object {
        private val logger = LoggerFactory.getLogger(GoogleOAuthClient::class.java)
    }

    private val allowedClientIds =
        allowedClientIdsConfig
            .split(",")
            .map(String::trim)
            .filter(String::isNotEmpty)
            .toSet()

    override fun getUserInfo(oauthToken: String): UserInfo = verifyIdToken(oauthToken)

    override fun getUserInfo(
        credentialType: SocialCredentialType,
        credential: String,
    ): UserInfo {
        if (credentialType != SocialCredentialType.ID_TOKEN) {
            throw InvalidSocialCredentialTypeException()
        }
        return verifyIdToken(credential)
    }

    private fun verifyIdToken(idToken: String): UserInfo {
        val googleTokenInfo =
            runCatching {
                restClient
                    .get()
                    .uri(
                        UriComponentsBuilder
                            .fromUriString(tokenInfoUrl)
                            .queryParam("id_token", idToken)
                            .build()
                            .toUri(),
                    ).retrieve()
                    .body<GoogleTokenInfo>()
            }.getOrElse { exception ->
                logTokenInfoFailure(exception)
                throw OAuthUserInfoFailedException()
            } ?: run {
                logger.warn("Google OAuth 진단 - reason=TOKEN_INFO_EMPTY_RESPONSE")
                throw OAuthUserInfoFailedException()
            }

        val issuerValid = googleTokenInfo.iss == "accounts.google.com" || googleTokenInfo.iss == "https://accounts.google.com"
        val audienceValid = allowedClientIds.isNotEmpty() && googleTokenInfo.aud in allowedClientIds
        val expirationValid = googleTokenInfo.exp.toLongOrNull()?.let { it > Instant.now().epochSecond } == true
        if (!issuerValid || !audienceValid || !expirationValid) {
            logger.info(
                "Google OAuth 진단 - reason=TOKEN_VALIDATION_FAILED issuerValid={} audienceValid={} " +
                    "expirationValid={} tokenAudience={}",
                issuerValid,
                audienceValid,
                expirationValid,
                googleTokenInfo.aud,
            )
            throw OAuthUserInfoFailedException()
        }

        return UserInfo(
            providerId = googleTokenInfo.sub,
            email = googleTokenInfo.email,
        )
    }

    private fun logTokenInfoFailure(exception: Throwable) {
        val responseException = exception as? RestClientResponseException
        val httpStatus = responseException?.statusCode?.value()?.toString() ?: "unavailable"
        val rootCauseType =
            generateSequence(exception) { it.cause }
                .take(16)
                .last()
                .javaClass
                .simpleName
                .ifBlank { "unknown" }
        val message =
            "Google OAuth 진단 - reason=TOKEN_INFO_REQUEST_FAILED exceptionType={} rootCauseType={} httpStatus={}"
        val arguments = arrayOf(exception.javaClass.simpleName, rootCauseType, httpStatus)

        if (responseException?.statusCode?.is4xxClientError == true) {
            logger.info(message, *arguments)
        } else {
            logger.warn(message, *arguments)
        }
    }

    private data class GoogleTokenInfo(
        val sub: String,
        val email: String?,
        val aud: String,
        val iss: String,
        val exp: String,
    )
}
