package dev.leusis.app.core

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

sealed class CallLaunchResult {
    data class Launched(val parsed: ParsedCallUri) : CallLaunchResult()
    data class NoSipClient(val parsed: ParsedCallUri) : CallLaunchResult()
    data class Error(val message: String) : CallLaunchResult()
}

object AgentCallLauncher {
    const val LINPHONE_PACKAGE = "org.linphone"
    const val LINPHONE_PLAY_STORE_URL = "https://play.google.com/store/apps/details?id=org.linphone"

    private fun startIntent(context: Context, intent: Intent) {
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun isLinphoneInstalled(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    LINPHONE_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(LINPHONE_PACKAGE, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun isSipHandlerAvailable(context: Context): Boolean {
        if (isLinphoneInstalled(context)) return true
        val pm = context.packageManager
        val sampleUri = Uri.parse("sip:agent@example.com")
        val viewIntent = Intent(Intent.ACTION_VIEW, sampleUri)
        val dialIntent = Intent(Intent.ACTION_DIAL, sampleUri)
        return viewIntent.resolveActivity(pm) != null || dialIntent.resolveActivity(pm) != null
    }

    fun launchCall(context: Context, rawCallUri: String): CallLaunchResult {
        val parsed = CallUriHelper.normalize(rawCallUri).getOrElse { err ->
            return CallLaunchResult.Error(err.message ?: "Invalid call URI")
        }
        val uri = Uri.parse(parsed.normalizedUri)

        return when (parsed.scheme) {
            CallScheme.TEL -> {
                try {
                    startIntent(context, Intent(Intent.ACTION_DIAL, uri))
                    LeusisState.log("Opening dialer for ${parsed.displayTarget}")
                    CallLaunchResult.Launched(parsed)
                } catch (_: ActivityNotFoundException) {
                    CallLaunchResult.Error("No phone dialer app found")
                }
            }

            CallScheme.SIP -> {
                try {
                    startIntent(context, Intent(Intent.ACTION_VIEW, uri))
                    LeusisState.log("Calling SIP agent: ${parsed.displayTarget}")
                    CallLaunchResult.Launched(parsed)
                } catch (_: ActivityNotFoundException) {
                    try {
                        startIntent(context, Intent(Intent.ACTION_DIAL, uri))
                        LeusisState.log("Calling SIP agent: ${parsed.displayTarget}")
                        CallLaunchResult.Launched(parsed)
                    } catch (_: ActivityNotFoundException) {
                        CallLaunchResult.NoSipClient(parsed)
                    }
                }
            }
        }
    }

    fun openLinphoneInstall(context: Context): Boolean {
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$LINPHONE_PACKAGE"))
        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(LINPHONE_PLAY_STORE_URL))
        return try {
            startIntent(context, marketIntent)
            true
        } catch (_: ActivityNotFoundException) {
            try {
                startIntent(context, webIntent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
    }
}
