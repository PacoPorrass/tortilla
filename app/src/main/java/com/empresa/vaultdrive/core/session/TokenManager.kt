package com.empresa.vaultdrive.core.session

import android.app.Activity
import android.content.Context
import android.util.Log
import com.microsoft.identity.client.*
import com.microsoft.identity.client.exception.MsalException
import com.microsoft.identity.client.exception.MsalUiRequiredException
import com.empresa.vaultdrive.R
import com.empresa.vaultdrive.core.security.Prefs
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val TAG = "VaultDrive"

sealed class AuthResult {
    data class Success(val token: String) : AuthResult()
    data class Error(val msg: String) : AuthResult()
    object Cancelled : AuthResult()
}

object TokenManager {
    val SCOPES = arrayOf("Files.ReadWrite", "Files.ReadWrite.All", "User.Read", "Sites.ReadWrite.All")
    private var msalApp: ISingleAccountPublicClientApplication? = null

    fun init(context: Context, onReady: () -> Unit) {
        PublicClientApplication.createSingleAccountPublicClientApplication(
            context, R.raw.msal_config,
            object : IPublicClientApplication.ISingleAccountApplicationCreatedListener {
                override fun onCreated(app: ISingleAccountPublicClientApplication) {
                    msalApp = app
                    onReady()
                }
                override fun onError(e: MsalException) {
                    Log.e(TAG, "MSAL init error: ${e.message}")
                    onReady()
                }
            })
    }

    // FLUJO CORRECTO:
    // 1. Si hay cuenta activa → intentar silent refresh primero
    // 2. Si silent falla por UI requerida → hacer signIn interactivo
    // 3. Si no hay cuenta → hacer signIn interactivo
    suspend fun signIn(activity: Activity): AuthResult {
        val app = msalApp ?: return AuthResult.Error("La app no está lista. Reinicia la aplicación.")

        // Paso 1: intentar obtener cuenta actual
        val account = getCurrentAccount(app)
        Log.d(TAG, "signIn: cuenta actual = ${account?.username}")

        if (account != null) {
            // Paso 2: intentar silent
            val silentResult = tryAcquireSilent(app, account)
            if (silentResult != null) {
                Log.d(TAG, "signIn: silent OK")
                saveToken(silentResult)
                return AuthResult.Success(silentResult.accessToken)
            }
            // Silent falló — necesita interacción del usuario
            Log.d(TAG, "signIn: silent falló, intentando interactivo")
        }

        // Paso 3: login interactivo
        return doInteractiveSignIn(app, activity)
    }

    private suspend fun getCurrentAccount(app: ISingleAccountPublicClientApplication): IAccount? =
        suspendCancellableCoroutine { cont ->
            app.getCurrentAccountAsync(object : ISingleAccountPublicClientApplication.CurrentAccountCallback {
                override fun onAccountLoaded(account: IAccount?) { cont.resume(account) }
                override fun onAccountChanged(prev: IAccount?, curr: IAccount?) { cont.resume(curr) }
                override fun onError(e: MsalException) {
                    Log.e(TAG, "getCurrentAccount error: ${e.message}")
                    cont.resume(null)
                }
            })
        }

    private suspend fun tryAcquireSilent(
        app: ISingleAccountPublicClientApplication,
        account: IAccount
    ): IAuthenticationResult? = suspendCancellableCoroutine { cont ->
        try {
            app.acquireTokenSilentAsync(
                AcquireTokenSilentParameters.Builder()
                    .forAccount(account)
                    .fromAuthority(account.authority)
                    .withScopes(SCOPES.toList())
                    .withCallback(object : SilentAuthenticationCallback {
                        override fun onSuccess(result: IAuthenticationResult) { cont.resume(result) }
                        override fun onError(e: MsalException) {
                            Log.d(TAG, "silent error: ${e.message}")
                            cont.resume(null)
                        }
                    }).build()
            )
        } catch (e: Exception) {
            Log.e(TAG, "tryAcquireSilent exc: ${e.message}")
            cont.resume(null)
        }
    }

    private suspend fun doInteractiveSignIn(
        app: ISingleAccountPublicClientApplication,
        activity: Activity
    ): AuthResult = suspendCancellableCoroutine { cont ->
        app.signIn(activity, null, SCOPES, object : AuthenticationCallback {
            override fun onSuccess(result: IAuthenticationResult) {
                saveToken(result)
                cont.resume(AuthResult.Success(result.accessToken))
            }
            override fun onError(e: MsalException) {
                Log.e(TAG, "interactive signIn error: ${e.message}")
                val msg = when {
                    e.message?.contains("already signed in", ignoreCase = true) == true ->
                        "Ya hay una sesión activa. Cierra sesión primero o reinicia la app."
                    e.message?.contains("network", ignoreCase = true) == true ->
                        "Sin conexión a internet. Comprueba tu red."
                    else -> "Error al iniciar sesión. Inténtalo de nuevo."
                }
                cont.resume(AuthResult.Error(msg))
            }
            override fun onCancel() { cont.resume(AuthResult.Cancelled) }
        })
    }

    suspend fun refreshSilently(): String? {
        val app = msalApp ?: return null
        val account = getCurrentAccount(app) ?: return null
        val result = tryAcquireSilent(app, account) ?: return null
        saveToken(result)
        return result.accessToken
    }

    fun signOut(onDone: () -> Unit) {
        msalApp?.signOut(object : ISingleAccountPublicClientApplication.SignOutCallback {
            override fun onSignOut() { Prefs.clear(); onDone() }
            override fun onError(e: MsalException) { Prefs.clear(); onDone() }
        }) ?: run { Prefs.clear(); onDone() }
    }

    private fun saveToken(result: IAuthenticationResult) {
        Prefs.token = result.accessToken
        Prefs.tokenExpiry = result.expiresOn.time
        Prefs.userName = result.account.username ?: ""
    }
}
