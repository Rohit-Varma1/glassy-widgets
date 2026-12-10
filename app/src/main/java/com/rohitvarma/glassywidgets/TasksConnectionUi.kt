package com.rohitvarma.glassywidgets

import android.accounts.AccountManager
import android.app.Activity
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.common.api.ApiException
import com.rohitvarma.glassywidgets.tasks.SyncResult
import com.rohitvarma.glassywidgets.tasks.TasksAuth
import com.rohitvarma.glassywidgets.tasks.TasksAuthorization
import com.rohitvarma.glassywidgets.tasks.TasksConnection
import com.rohitvarma.glassywidgets.tasks.TasksStore
import com.rohitvarma.glassywidgets.tasks.TasksSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Connect, reconnect or disconnect Google Tasks: pick a Google account, approve Google's consent
 * screen, then fetch once so the result (or a clear error) shows straight away.
 * [onChanged] runs after anything that may change the lists or tasks.
 */
@Composable
internal fun TasksConnectionSection(onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var connection by remember { mutableStateOf(TasksStore.connection(context)) }
    var account by remember { mutableStateOf(TasksStore.account(context)) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pendingEmail by remember { mutableStateOf<String?>(null) }

    fun afterConnected(email: String) {
        Log.i(TAG, "Permission granted; fetching")
        TasksStore.connect(context, email)
        account = email
        busy = true
        status = "Fetching your tasks…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { TasksSync.refresh(context) }
            busy = false
            connection = TasksStore.connection(context)
            status = when (result) {
                SyncResult.OK -> null
                SyncResult.NEEDS_CONSENT -> "Google wants the permission confirmed again."
                else -> "Connected, but fetching failed. The widget will try again shortly."
            }
            WidgetUpdater.refreshAll(context)
            onChanged()
        }
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        Log.i(TAG, "Consent screen returned resultCode=${result.resultCode}")
        val email = pendingEmail ?: return@rememberLauncherForActivityResult
        if (result.resultCode != Activity.RESULT_OK) {
            busy = false
            // Google ends its screen this way both when you back out and when it rejects the app
            // ("not registered to use OAuth2.0"), which it never reports to the app directly.
            status = "Google didn't finish connecting. If you backed out, try again. Otherwise this app " +
                "isn't registered with Google yet (Firebase project example-firebase-project, package " +
                "com.rohitvarma.glassywidgets); registering takes a few minutes to apply."
            return@rememberLauncherForActivityResult
        }
        runCatching { TasksAuth.completeConsent(context, result.data) }
            .onSuccess { afterConnected(email) }
            .onFailure {
                Log.w(TAG, "Consent result unreadable: ${it.javaClass.simpleName} ${(it as? ApiException)?.statusCode ?: ""}")
                busy = false
                status = describe(it)
            }
    }

    fun authorize(email: String) {
        pendingEmail = email
        busy = true
        status = null
        scope.launch {
            runCatching { TasksAuth.authorize(context, email) }
                .onSuccess { auth ->
                    Log.i(TAG, "Authorize: ${auth.javaClass.simpleName}")
                    when (auth) {
                        is TasksAuthorization.Granted -> afterConnected(email)
                        is TasksAuthorization.ConsentRequired ->
                            consent.launch(IntentSenderRequest.Builder(auth.pendingIntent.intentSender).build())
                    }
                }
                .onFailure {
                    Log.w(TAG, "Authorize failed: ${it.javaClass.simpleName} ${(it as? ApiException)?.statusCode ?: ""}")
                    busy = false
                    status = describe(it)
                }
        }
    }

    val chooseAccount = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val email = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        Log.i(TAG, "Account picker returned resultCode=${result.resultCode} picked=${email != null}")
        if (result.resultCode == Activity.RESULT_OK && email != null) authorize(email)
    }
    fun pickAccount() = chooseAccount.launch(
        AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null),
    )

    Section(
        "Google Tasks",
        when (connection) {
            TasksConnection.NONE -> "Pick the Google account that has your tasks. The widget can read them and tick them off; nothing else is touched."
            TasksConnection.CONNECTED -> "Connected as $account."
            TasksConnection.NEEDS_CONSENT -> "Google wants the permission for $account confirmed again."
        },
    ) {
        status?.let { Text(it, color = if (busy) Muted else Accent, fontSize = 13.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when (connection) {
                TasksConnection.NONE -> Button(
                    onClick = ::pickAccount,
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black),
                ) { Text("Connect Google Tasks") }
                TasksConnection.NEEDS_CONSENT -> Button(
                    onClick = { account?.let(::authorize) },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black),
                ) { Text("Reconnect") }
                TasksConnection.CONNECTED -> {
                    OutlinedButton(onClick = ::pickAccount, enabled = !busy) { Text("Switch account", color = Color.White) }
                    OutlinedButton(
                        onClick = {
                            val email = account ?: return@OutlinedButton
                            scope.launch {
                                runCatching { TasksAuth.revoke(context, email) }
                                TasksStore.disconnect(context)
                                connection = TasksConnection.NONE
                                account = null
                                status = null
                                WidgetUpdater.refreshAll(context)
                                onChanged()
                            }
                        },
                        enabled = !busy,
                    ) { Text("Disconnect", color = Color.White) }
                }
            }
        }
    }
}

private const val TAG = "GlassyTasks"

/** A readable reason, with Google's status code for the cases that need fixing outside the app. */
private fun describe(error: Throwable): String {
    val code = (error as? ApiException)?.statusCode
    return when (code) {
        // DEVELOPER_ERROR: the app's package and signing key are not registered with Google.
        10 -> "Google refused the request (code 10): this app is not registered for Google sign-in yet."
        7 -> "No network. Try again when online."
        null -> "Could not connect: ${error.javaClass.simpleName}"
        else -> "Google refused the request (code $code)."
    }
}
