package com.ma.sms.android.data.api

import com.ma.sms.android.BuildConfig
import com.ma.sms.android.auth.KeycloakAuthManager
import com.ma.sms.android.auth.TokenManager
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

class AuthInterceptor(
    private val tokenManager: TokenManager,
    private val keycloakAuthManager: KeycloakAuthManager
) : Interceptor {

    // Permet au backend de savoir quelle version de l'app chaque agent utilise (cf.
    // AppVersionTrackingFilter) - sans ca, impossible de verifier a posteriori si un agent est a
    // jour quand un comportement attendu seulement sur une version recente echoue sur le terrain
    // (incident dossier 910, decembre 2026).
    private fun Request.Builder.addVersionHeaders(): Request.Builder = this
        .addHeader("X-App-Version-Name", BuildConfig.VERSION_NAME)
        .addHeader("X-App-Version-Code", BuildConfig.VERSION_CODE.toString())

    override fun intercept(chain: Interceptor.Chain): Response {
        val token = getValidToken() ?: return chain.proceed(chain.request())

        val request = chain.request().newBuilder()
            .addHeader("Authorization", "Bearer $token")
            .addHeader("X-Active-Role", "ROLE_AGENT_TERRAIN")
            .addVersionHeaders()
            .build()

        val response = chain.proceed(request)

        if (response.code == 401) {
            response.close()
            val newToken = runBlocking { keycloakAuthManager.refreshAccessToken().getOrNull() }
                ?: return response
            val retryRequest = chain.request().newBuilder()
                .addHeader("Authorization", "Bearer $newToken")
                .addHeader("X-Active-Role", "ROLE_AGENT_TERRAIN")
                .addVersionHeaders()
                .build()
            return chain.proceed(retryRequest)
        }

        return response
    }

    private fun getValidToken(): String? {
        if (tokenManager.isAccessTokenValid()) return tokenManager.accessToken
        return runBlocking { keycloakAuthManager.refreshAccessToken().getOrNull() }
    }
}
