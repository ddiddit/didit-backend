package com.didit.application.auth

import com.didit.application.auth.dto.EmailVerificationStartResult
import com.didit.application.auth.dto.SocialLoginCommand
import com.didit.application.auth.dto.SocialLoginResult
import com.didit.application.auth.dto.SocialLoginStatus
import com.didit.application.auth.exception.EmailVerificationAttemptsExceededException
import com.didit.application.auth.exception.ExpiredEmailVerificationException
import com.didit.application.auth.exception.ExpiredSocialLoginSessionException
import com.didit.application.auth.exception.InvalidEmailVerificationException
import com.didit.application.auth.exception.InvalidSocialLoginSessionException
import com.didit.application.auth.exception.UnsupportedOAuthProviderException
import com.didit.application.auth.provided.SocialAuth
import com.didit.application.auth.required.AppleTokenClient
import com.didit.application.auth.required.AppleTokenProtector
import com.didit.application.auth.required.EmailVerificationChallengeRepository
import com.didit.application.auth.required.OAuthClientFactory
import com.didit.application.auth.required.SocialIdentityRepository
import com.didit.application.auth.required.SocialLoginSessionRepository
import com.didit.application.auth.required.UserRepository
import com.didit.application.notification.required.EmailSender
import com.didit.domain.auth.Provider
import com.didit.domain.auth.SocialCredentialType
import com.didit.domain.auth.SocialIdentity
import com.didit.domain.auth.SocialLoginSession
import com.didit.domain.auth.User
import com.didit.domain.auth.UserRegisterRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDateTime

@Service
class SocialAuthService(
    private val userRepository: UserRepository,
    private val identityRepository: SocialIdentityRepository,
    private val sessionRepository: SocialLoginSessionRepository,
    private val challengeRepository: EmailVerificationChallengeRepository,
    private val oAuthClientFactory: OAuthClientFactory,
    private val challengeManager: EmailVerificationChallengeManager,
    private val loginCompletionService: LoginCompletionService,
    private val emailSender: EmailSender,
    private val passwordEncoder: PasswordEncoder,
    transactionManager: PlatformTransactionManager,
    @param:Value("\${social-login.session-expiry-minutes:15}") private val sessionExpiryMinutes: Long,
    @param:Value("\${social-login.email-verification.max-attempts:5}") private val maxAttempts: Int,
    @param:Value("\${social-login.apple-enabled:false}") private val appleEnabled: Boolean,
    private val appleTokenClient: AppleTokenClient,
    private val appleTokenProtector: AppleTokenProtector,
) : SocialAuth {
    private val loginTransaction = TransactionTemplate(transactionManager)

    override fun login(command: SocialLoginCommand): SocialLoginResult {
        val (provider, credentialType, credential, redirectUri, nonce, authorizationCode) = command
        if (provider == Provider.APPLE && !appleEnabled) throw UnsupportedOAuthProviderException()

        val appleExchange =
            when {
                provider == Provider.APPLE && credentialType == SocialCredentialType.ID_TOKEN && !authorizationCode.isNullOrBlank() ->
                    appleTokenClient.exchangeNativeAuthorizationCode(credential, authorizationCode)
                provider == Provider.APPLE && credentialType == SocialCredentialType.AUTHORIZATION_CODE ->
                    appleTokenClient.exchangeWebAuthorizationCode(credential, redirectUri, nonce)
                else -> null
            }
        val userInfo =
            appleExchange?.userInfo
                ?: oAuthClientFactory.getClient(provider).getUserInfo(credentialType, credential, redirectUri, nonce)
        val appleToken =
            appleExchange?.let {
                ProtectedAppleToken(
                    refreshToken = appleTokenProtector.protect(it.refreshToken),
                    clientId = it.clientId,
                )
            }

        return loginTransaction.execute {
            findActiveUser(provider, userInfo.providerId)?.let { user ->
                saveAppleToken(provider, userInfo.providerId, appleToken)
                return@execute authenticated(user, provider, false)
            }

            if (provider == Provider.APPLE) {
                return@execute registerAndAuthenticate(
                    provider = provider,
                    providerId = userInfo.providerId,
                    email = userInfo.email?.trim()?.lowercase(),
                    appleRefreshToken = appleToken?.refreshToken,
                    appleTokenClientId = appleToken?.clientId,
                )
            }

            val rawSessionToken = SocialTokenCodec.generate()
            sessionRepository.save(
                SocialLoginSession(
                    tokenHash = SocialTokenCodec.hash(rawSessionToken),
                    provider = provider,
                    providerId = userInfo.providerId,
                    providerEmail = userInfo.email?.trim()?.lowercase(),
                    expiresAt = LocalDateTime.now().plusMinutes(sessionExpiryMinutes),
                    appleRefreshToken = appleToken?.refreshToken,
                    appleTokenClientId = appleToken?.clientId,
                ),
            )

            SocialLoginResult(
                status = SocialLoginStatus.EMAIL_VERIFICATION_REQUIRED,
                loginSessionToken = rawSessionToken,
                emailHint = userInfo.email?.let(::maskEmail),
            )
        } ?: error("소셜 로그인 트랜잭션이 결과를 반환하지 않았습니다.")
    }

    override fun startEmailVerification(
        loginSessionToken: String,
        email: String,
    ): EmailVerificationStartResult {
        val challenge = challengeManager.create(loginSessionToken, email)

        emailSender.send(
            to = challenge.email,
            subject = "[디딧] 이메일 인증번호 안내",
            body = verificationEmailBody(challenge.rawCode),
        )

        return EmailVerificationStartResult(expiresInSeconds = challenge.expiresInSeconds)
    }

    @Transactional(
        noRollbackFor = [
            InvalidEmailVerificationException::class,
            EmailVerificationAttemptsExceededException::class,
        ],
    )
    override fun verifyEmail(
        loginSessionToken: String,
        code: String,
    ): SocialLoginResult {
        val now = LocalDateTime.now()
        val session =
            sessionRepository.findByTokenHashForUpdate(SocialTokenCodec.hash(loginSessionToken))
                ?: throw InvalidSocialLoginSessionException()
        if (session.isConsumed) throw InvalidSocialLoginSessionException()
        if (session.isExpired(now)) throw ExpiredSocialLoginSessionException()

        val challenge =
            challengeRepository.findActiveBySessionIdForUpdate(session.id).firstOrNull()
                ?: throw InvalidEmailVerificationException()
        if (challenge.isExpired(now)) throw ExpiredEmailVerificationException()
        if (challenge.attemptCount >= maxAttempts) throw EmailVerificationAttemptsExceededException()

        if (!passwordEncoder.matches(code.trim(), challenge.otpHash)) {
            challenge.recordFailure()
            if (challenge.attemptCount >= maxAttempts) {
                challenge.invalidate(now)
                challengeRepository.save(challenge)
                throw EmailVerificationAttemptsExceededException()
            }
            challengeRepository.save(challenge)
            throw InvalidEmailVerificationException()
        }

        val result = resolveVerifiedAccount(session, challenge.email)
        challenge.verify(now)
        session.consume(now)
        challengeRepository.save(challenge)
        sessionRepository.save(session)
        return result
    }

    private fun findActiveUser(
        provider: Provider,
        providerId: String,
    ): User? {
        identityRepository.findByProviderAndProviderId(provider, providerId)?.let { identity ->
            val user = userRepository.findById(identity.userId)
            if (user != null && !user.isDeleted) return user
            identityRepository.delete(identity)
        }

        return userRepository.findByProviderAndProviderId(provider, providerId)?.also { user ->
            identityRepository.save(SocialIdentity.create(user.id, provider, providerId))
        }
    }

    private fun resolveVerifiedAccount(
        session: SocialLoginSession,
        normalizedEmail: String,
    ): SocialLoginResult {
        findActiveUser(session.provider, session.providerId)?.let { user ->
            return authenticated(user, session.provider, false)
        }

        val matchingUsers = userRepository.findAllActiveByNormalizedEmail(normalizedEmail)
        if (matchingUsers.size > 1) return supportRequired()

        val user = matchingUsers.singleOrNull()
        if (user != null && user.provider != session.provider) return supportRequired()

        if (user != null) {
            identityRepository.save(identityFromSession(user.id, session))
            return authenticated(user, session.provider, false)
        }

        return registerAndAuthenticate(
            provider = session.provider,
            providerId = session.providerId,
            email = normalizedEmail,
            appleRefreshToken = session.appleRefreshToken,
            appleTokenClientId = session.appleTokenClientId,
        )
    }

    private fun registerAndAuthenticate(
        provider: Provider,
        providerId: String,
        email: String?,
        appleRefreshToken: String?,
        appleTokenClientId: String?,
    ): SocialLoginResult {
        val newUser =
            userRepository.save(
                User.register(
                    UserRegisterRequest(
                        provider = provider,
                        providerId = providerId,
                        email = email,
                    ),
                ),
            )
        identityRepository.save(
            SocialIdentity.create(
                userId = newUser.id,
                provider = provider,
                providerId = providerId,
                appleRefreshToken = appleRefreshToken,
                appleTokenClientId = appleTokenClientId,
            ),
        )
        return authenticated(newUser, provider, true)
    }

    private fun saveAppleToken(
        provider: Provider,
        providerId: String,
        token: ProtectedAppleToken?,
    ) {
        if (provider != Provider.APPLE || token == null) return
        identityRepository.findByProviderAndProviderId(provider, providerId)?.let {
            it.updateAppleToken(token.refreshToken, token.clientId)
            identityRepository.save(it)
        }
    }

    private fun identityFromSession(
        userId: java.util.UUID,
        session: SocialLoginSession,
    ) = SocialIdentity.create(
        userId = userId,
        provider = session.provider,
        providerId = session.providerId,
        appleRefreshToken = session.appleRefreshToken,
        appleTokenClientId = session.appleTokenClientId,
    )

    private fun authenticated(
        user: User,
        provider: Provider,
        isNewUser: Boolean,
    ) = SocialLoginResult(
        status = SocialLoginStatus.AUTHENTICATED,
        token = loginCompletionService.complete(user, provider, isNewUser),
    )

    private fun supportRequired() = SocialLoginResult(status = SocialLoginStatus.SUPPORT_REQUIRED)

    private fun maskEmail(email: String): String {
        val parts = email.split("@", limit = 2)
        if (parts.size != 2) return "***"
        val local = parts[0]
        val visible = local.take(1)
        return "$visible***@${parts[1]}"
    }

    private fun verificationEmailBody(code: String): String =
        """
        <div style="font-family: sans-serif; line-height: 1.6">
          <h2>디딧 이메일 인증</h2>
          <p>아래 인증번호를 로그인 화면에 입력해주세요.</p>
          <p style="font-size: 28px; font-weight: bold; letter-spacing: 6px">$code</p>
          <p>인증번호는 10분 동안 유효합니다. 본인이 요청하지 않았다면 이 메일을 무시해주세요.</p>
        </div>
        """.trimIndent()

    private data class ProtectedAppleToken(
        val refreshToken: String,
        val clientId: String,
    )
}
