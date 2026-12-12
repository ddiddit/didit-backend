package com.didit.application.auth.required

interface AppleUserMigrationClient {
    fun issueMigrationAccessToken(clientId: String): String

    fun generateTransferId(
        accessToken: String,
        clientId: String,
        sourceProviderId: String,
        targetTeamId: String,
    ): String
}
