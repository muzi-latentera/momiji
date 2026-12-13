// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.crete

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.metallic.chiaki.BuildConfig

/**
 * Momiji built into CreteOS (BuildConfig.CRETE_BUILD): how its screens talk to CreteOS, which runs in another process
 * of the same app. Every broadcast goes only to CreteOS and needs CreteOS's signature permission. Outside the CreteOS
 * build none of this sends anything.
 */
object CreteOS
{
	private const val TAG = "CreteOS"
	const val PACKAGE = "io.latent.creteos"
	const val PERMISSION = "io.latent.creteos.permission.STREAM_STATS"

	/** CreteOS started this stream (its launch cover is beneath) */
	const val EXTRA_KEEP = "CreteKeepStream"
	/** CreteOS's launch: reported as running at the first video frame and as ended when the stream closes */
	const val EXTRA_TOKEN = "CreteSessionToken"
	/** The registered console to play (its MAC); without it, the one played last or the only one */
	const val EXTRA_CONSOLE_MAC = "CreteConsoleMac"
	const val EXTRA_GAME_NAME = "CreteGameName"

	private const val ACTION_SESSION = "io.latent.creteos.action.GFN_SESSION"
	private const val ACTION_PROGRESS = "io.latent.creteos.action.LAUNCH_PROGRESS"
	private const val ACTION_MENU = "io.latent.creteos.action.OPEN_GAME_MENU"
	private const val ACTION_NOTICE = "io.latent.creteos.action.STREAM_NOTICE"
	const val ACTION_CANCEL_LAUNCH = "io.latent.creteos.action.CANCEL_LAUNCH"
	const val ACTION_COVER = "io.latent.creteos.action.LAUNCH_COVER"

	val built get() = BuildConfig.CRETE_BUILD

	private fun send(context: Context, intent: Intent)
	{
		if(!built)
			return
		runCatching { context.sendBroadcast(intent.setPackage(PACKAGE), PERMISSION) }
			.onFailure { Log.w(TAG, "CreteOS did not get ${intent.action}", it) }
	}

	/**
	 * The launch's stream shows its first picture (running) or has closed (not running). [error]: why it ended before
	 * it streamed, shown on CreteOS's cover.
	 */
	fun reportSession(context: Context, token: String?, running: Boolean, error: String? = null)
	{
		token ?: return
		send(context, Intent(ACTION_SESSION).putExtra("sessionToken", token).putExtra("running", running)
			.apply { if(error != null) putExtra("error", error) })
	}

	/** A step of finding, waking and connecting to the console, for CreteOS's launch cover */
	fun progress(context: Context, message: String) =
		send(context, Intent(ACTION_PROGRESS).putExtra("message", message))

	/** A notice on CreteOS's glasses banner instead of a dialog of Momiji's own */
	fun notice(context: Context, title: String, detail: String?, warning: Boolean, fallback: () -> Unit) =
		ordered(context, Intent(ACTION_NOTICE).putExtra("title", title).putExtra("detail", detail)
			.putExtra("warning", warning)) { if(!it) fallback() }

	/** CreteOS's game menu where Momiji's own would open; Momiji's opens when CreteOS cannot */
	fun requestMenu(context: Context, fallback: () -> Unit) =
		ordered(context, Intent(ACTION_MENU)) { if(!it) fallback() }

	/** An ordered broadcast to CreteOS; [answer] gets whether CreteOS answered OK (false without CreteOS) */
	fun ordered(context: Context, intent: Intent, answer: (Boolean) -> Unit)
	{
		if(!built)
		{
			answer(false)
			return
		}
		val sent = runCatching {
			context.sendOrderedBroadcast(intent.setPackage(PACKAGE), PERMISSION, object: BroadcastReceiver()
			{
				override fun onReceive(c: Context, i: Intent) = answer(resultCode == Activity.RESULT_OK)
			}, Handler(Looper.getMainLooper()), Activity.RESULT_CANCELED, null, null)
		}.isSuccess
		if(!sent)
			answer(false)
	}
}
