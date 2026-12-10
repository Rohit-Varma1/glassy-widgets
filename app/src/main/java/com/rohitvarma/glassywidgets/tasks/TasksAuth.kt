package com.rohitvarma.glassywidgets.tasks

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal sealed interface TasksAuthorization {
    data class Granted(val accessToken: String) : TasksAuthorization
    data class ConsentRequired(val pendingIntent: PendingIntent) : TasksAuthorization
}

/**
 * Google Tasks permission through Google's authorization client, as Alarmy does it. Once granted,
 * [authorize] returns a fresh token silently, so the widget can refresh in the background.
 */
internal object TasksAuth {
    /** Read and write: ticking a task off in the widget completes it in Google Tasks. */
    const val TASKS_SCOPE = "https://www.googleapis.com/auth/tasks"
    private const val GOOGLE_ACCOUNT_TYPE = "com.google"

    suspend fun authorize(context: Context, accountEmail: String): TasksAuthorization {
        val result = Identity.getAuthorizationClient(context).authorize(request(accountEmail)).await()
        val token = result.accessToken?.takeIf { it.isNotBlank() }
        return if (token != null) {
            TasksAuthorization.Granted(token)
        } else {
            TasksAuthorization.ConsentRequired(
                requireNotNull(result.pendingIntent) { "Google returned neither a token nor a consent screen" },
            )
        }
    }

    fun completeConsent(context: Context, data: Intent?): String {
        val result = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
        return requireNotNull(result.accessToken?.takeIf { it.isNotBlank() }) { "Consent finished without a token" }
    }

    suspend fun revoke(context: Context, accountEmail: String) {
        Identity.getAuthorizationClient(context).revokeAccess(
            RevokeAccessRequest.builder()
                .setAccount(Account(accountEmail, GOOGLE_ACCOUNT_TYPE))
                .setScopes(listOf(Scope(TASKS_SCOPE)))
                .build(),
        ).await()
    }

    private fun request(accountEmail: String) = AuthorizationRequest.builder()
        .setAccount(Account(accountEmail, GOOGLE_ACCOUNT_TYPE))
        .setRequestedScopes(listOf(Scope(TASKS_SCOPE)))
        .build()
}

internal suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { continuation.resume(it) }
    addOnFailureListener { continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}
