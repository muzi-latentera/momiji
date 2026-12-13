// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.crete

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import com.metallic.chiaki.stream.StreamActivity
import java.lang.ref.WeakReference

/**
 * Built into CreteOS: CreteOS's game menu lists this stream's settings and changes them, so they live in CreteOS's own
 * menu instead of Momiji's stream menu. Same protocol as the built-in GeForce NOW and Moonlight V+:
 *  - MSG_READ (1): the reply carries "items" (one Bundle per setting) and "active".
 *  - MSG_PERFORM (2) with "item", "direction" (-1, 0, 1) and "delayMs": change one, then reply as for a read.
 * The service is not exported; CreteOS binds it by name from its own package.
 */
object CreteRemotePlayControl
{
	const val MSG_READ = 1
	const val MSG_PERFORM = 2
	private const val TAG = "CreteRemotePlayControl"

	@Volatile private var stream: WeakReference<StreamActivity>? = null
	val current: StreamActivity? get() = stream?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

	fun attach(activity: StreamActivity) { stream = WeakReference(activity) }
	fun release(activity: StreamActivity) { if(stream?.get() === activity) stream = null }

	private fun item(key: String, label: String, kind: String, value: String? = null, detail: String? = null,
		on: Boolean = false, icon: String = "settings", closesMenu: Boolean = false) = Bundle().apply {
		putString("key", key); putString("label", label); putString("kind", kind); putString("value", value)
		putString("detail", detail); putBoolean("on", on); putString("icon", icon); putBoolean("closesMenu", closesMenu)
	}

	fun state(): Bundle = Bundle().apply {
		val activity = current
		putBoolean("active", activity != null)
		putParcelableArrayList("items", ArrayList(runCatching { activity?.let(::items) }.getOrNull().orEmpty()))
	}

	private fun items(activity: StreamActivity): List<Bundle> = buildList {
		add(item("ps", "PS button", "ACTION", detail = "The console's home screen, to start a game", icon = "controller",
			closesMenu = true))
		add(item("stats", "Stream statistics", "TOGGLE", detail = "Frame rate, bitrate, loss and latency over the game",
			on = activity.creteStatsVisible, icon = "stats"))
		activity.creteUpscaling?.let { enabled ->
			add(item("upscale", "Super resolution", "TOGGLE", detail = "Sharper upscaling of the stream", on = enabled,
				icon = "sharpen"))
		}
		add(item("rest", "Put the console in rest mode", "ACTION", detail = "Ends the stream", icon = "power",
			closesMenu = true))
	}

	fun perform(key: String, direction: Int)
	{
		val activity = current ?: return
		when(key)
		{
			"ps" -> activity.cretePressPsButton()
			"stats" -> activity.creteSetStatsVisible(!activity.creteStatsVisible)
			"upscale" -> activity.creteUpscaling?.let { activity.creteSetUpscaling(!it) }
			"rest" -> activity.creteRestMode()
			"quit" -> activity.finish()
		}
	}
}

/** Answers CreteOS's game menu (see [CreteRemotePlayControl]); CreteOS build only. */
class CreteRemotePlayControlService: Service()
{
	private val handler = Handler(Looper.getMainLooper()) { message ->
		if(!CreteOS.built)
			return@Handler true
		if(message.what == CreteRemotePlayControl.MSG_PERFORM)
		{
			val key = message.data?.getString("item")
			val direction = message.data?.getInt("direction") ?: 0
			// Buttons: CreteOS closes its menu first and asks for a short wait
			val delayMs = (message.data?.getLong("delayMs") ?: 0L).coerceIn(0L, 2_000L)
			if(key != null)
				Handler(Looper.getMainLooper()).postDelayed({
					runCatching { CreteRemotePlayControl.perform(key, direction) }
						.onFailure { Log.w("CreteRemotePlayControl", "CreteOS could not change $key", it) }
				}, delayMs)
		}
		val reply = message.replyTo
		if(reply != null)
			Handler(Looper.getMainLooper()).postDelayed({
				runCatching { reply.send(Message.obtain(null, message.what).apply { data = CreteRemotePlayControl.state() }) }
			}, if(message.what == CreteRemotePlayControl.MSG_PERFORM) 150L else 0L)
		true
	}
	private val messenger = Messenger(handler)

	override fun onBind(intent: Intent?): IBinder = messenger.binder
}
