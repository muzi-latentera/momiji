// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.crete

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import com.metallic.chiaki.R
import com.metallic.chiaki.common.DiscoveredDisplayHost
import com.metallic.chiaki.common.DisplayHost
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.common.PsnAccount
import com.metallic.chiaki.common.PsnDisplayHost
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.common.ext.viewModelFactory
import com.metallic.chiaki.common.getDatabase
import com.metallic.chiaki.lib.ConnectInfo
import com.metallic.chiaki.lib.DiscoveryHost
import com.metallic.chiaki.main.MainViewModel
import com.metallic.chiaki.shortcut.ConsoleShortcuts
import com.metallic.chiaki.stream.StreamActivity

/**
 * Built into CreteOS: Play on a PlayStation game. Finds the registered console the way Momiji's own play shortcut does,
 * without its screens: at home through discovery (waking it from rest first), else through PSN. Then starts the
 * stream, which keeps CreteOS's cover until its first frame. This window is see-through and shows nothing; each step
 * goes to CreteOS's cover instead, and holding B there cancels.
 *
 * Extras: [CreteOS.EXTRA_TOKEN] (CreteOS's launch), [CreteOS.EXTRA_CONSOLE_MAC] (optional), [CreteOS.EXTRA_GAME_NAME].
 * [ACTION_STOP] ends the stream instead (CreteOS's End stream).
 */
class CreteConnectActivity: AppCompatActivity()
{
	companion object
	{
		private const val TAG = "CreteConnect"
		const val ACTION_STOP = "io.latent.creteos.remoteplay.STOP"
		/** Discovery, PSN and a console waking from rest take a while, but not this long */
		private const val FIND_TIMEOUT_MS = 30_000L
		private const val WAKE_TIMEOUT_MS = 90_000L
		private const val SESSION_KEY_SIZE = 0x10
		private const val CANCEL_HOLD_MS = 1_200L
	}

	private lateinit var viewModel: MainViewModel
	private val handler = Handler(Looper.getMainLooper())
	private var console: RegisteredHost? = null
	private var waking: DiscoveredDisplayHost? = null
	private var done = false
	private val token get() = intent.getStringExtra(CreteOS.EXTRA_TOKEN)

	private val timeout = Runnable {
		fail(if(waking != null) "The console did not wake up" else "The console was not found",
			if(PsnAccount(this).isSignedIn) "Check that it is on or in rest mode, and on the network."
			else "Check that it is on or in rest mode on this network. To play away from home, sign in to PSN in Remote Play setup.")
	}
	private val cancelHold = Runnable {
		Log.i(TAG, "B held on CreteOS's cover: cancelling")
		CreteOS.ordered(this, Intent(CreteOS.ACTION_CANCEL_LAUNCH)) { }
		finishQuietly()
	}

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		if(intent.action == ACTION_STOP)
		{
			CreteRemotePlayControl.current?.finish()
			finish()
			return
		}
		if(savedInstanceState != null)
		{
			finish()
			return
		}
		viewModel = ViewModelProvider(this, viewModelFactory {
			MainViewModel(getDatabase(this), Preferences(this), PsnAccount(this), getString(R.string.display_host_main_ps4),
				getSystemService(ConnectivityManager::class.java))
		})[MainViewModel::class.java]
		viewModel.discoveryManager.active = true
		val wantedMac = intent.getLongExtra(CreteOS.EXTRA_CONSOLE_MAC, -1L).takeIf { it >= 0 }
		viewModel.registeredHosts.observe(this, Observer { hosts ->
			if(console != null || done)
				return@Observer
			val chosen = chooseConsole(hosts, wantedMac)
			if(chosen == null)
			{
				fail("Remote Play is not set up", "Register your PS5 in CreteOS Settings › Remote Play first.")
				return@Observer
			}
			console = chosen
			val name = ConsoleShortcuts.console(this, chosen, null).name
			CreteOS.progress(this, "Looking for $name…")
			viewModel.displayHosts.value?.let { connectWhenFound(it) }
		})
		viewModel.displayHosts.observe(this, Observer { connectWhenFound(it) })
		handler.postDelayed(timeout, FIND_TIMEOUT_MS)
	}

	override fun onStart()
	{
		super.onStart()
		if(::viewModel.isInitialized)
		{
			viewModel.checkNetwork()
			viewModel.discoveryManager.resume()
			viewModel.refreshPsnConsoles()
		}
	}

	override fun onStop()
	{
		super.onStop()
		if(::viewModel.isInitialized)
			viewModel.discoveryManager.pause()
	}

	override fun onDestroy()
	{
		super.onDestroy()
		handler.removeCallbacksAndMessages(null)
	}

	/** The console asked for, else the one played last, else the only registered one (a PS5 first) */
	private fun chooseConsole(hosts: List<RegisteredHost>, mac: Long?): RegisteredHost?
	{
		if(hosts.isEmpty())
			return null
		mac?.let { wanted -> hosts.firstOrNull { it.serverMac.value == wanted }?.let { return it } }
		ConsoleShortcuts.lastPlayed(this)?.let { last -> hosts.firstOrNull { it.serverMac.value == last.mac }?.let { return it } }
		return hosts.sortedByDescending { it.target.isPS5 }.first()
	}

	/** Like Momiji's play shortcut: preferably as discovery found it here, else through PSN */
	private fun connectWhenFound(hosts: List<DisplayHost>)
	{
		val chosen = console ?: return
		if(done)
			return
		val matches = hosts.filter { it.registeredHost?.serverMac?.value == chosen.serverMac.value }
		val discovered = matches.filterIsInstance<DiscoveredDisplayHost>().firstOrNull()
		val waitingFor = waking
		if(discovered != null)
		{
			when(discovered.discoveredHost.state)
			{
				DiscoveryHost.State.READY -> connect(discovered, chosen)
				DiscoveryHost.State.STANDBY -> if(waitingFor == null) wake(discovered, chosen)
				else -> {}
			}
			return
		}
		if(waitingFor != null || !viewModel.isLocalSearchDone)
			return
		matches.filterIsInstance<PsnDisplayHost>().firstOrNull()?.let { connect(it, chosen) }
	}

	private fun wake(host: DiscoveredDisplayHost, registered: RegisteredHost)
	{
		waking = host
		CreteOS.progress(this, "Waking ${host.name ?: "the console"} from rest mode…")
		viewModel.discoveryManager.sendWakeup(host.host, registered.rpRegistKey, registered.target.isPS5)
		handler.removeCallbacks(timeout)
		handler.postDelayed(timeout, WAKE_TIMEOUT_MS)
	}

	private fun connect(host: DisplayHost, registered: RegisteredHost)
	{
		if(done)
			return
		done = true
		handler.removeCallbacks(timeout)
		val preferences = Preferences(this)
		ConsoleShortcuts.played(this, ConsoleShortcuts.console(this, registered, host.name))
		val info = if(host is PsnDisplayHost)
		{
			CreteOS.progress(this, "Connecting to ${host.name ?: "the console"} over the internet…")
			ConnectInfo(host.isPS5, host.host, registered.rpRegistKey, registered.rpKey,
				preferences.videoProfile(registered.serverMac, host.isPS5, away = true),
				enableDualSense = host.isPS5 && preferences.dualSenseEnabled, psnConsoleUid = host.consoleUid)
		}
		else
		{
			CreteOS.progress(this, "Connecting to ${host.name ?: "the console"}…")
			ConnectInfo(host.isPS5, host.host, registered.rpRegistKey, registered.rpKey,
				preferences.videoProfile(registered.serverMac, host.isPS5, away = false),
				enableDualSense = host.isPS5 && preferences.dualSenseEnabled)
		}
		Log.i(TAG, "Connecting to ${host.name} (${if(host is PsnDisplayHost) "PSN" else "home"})")
		startActivity(Intent(this, StreamActivity::class.java)
			.putExtra(StreamActivity.EXTRA_CONNECT_INFO, info)
			.putExtra(CreteOS.EXTRA_KEEP, true)
			.putExtra(CreteOS.EXTRA_TOKEN, token)
			.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
		overridePendingTransition(0, 0)
		finish()
	}

	/** Not reachable: CreteOS shows why on its banner and ends its launch */
	private fun fail(title: String, detail: String)
	{
		if(done)
			return
		done = true
		Log.w(TAG, "$title: $detail")
		// CreteOS's cover says why (its launch fails with this message)
		CreteOS.reportSession(this, token, false, "$title. $detail")
		finish()
		overridePendingTransition(0, 0)
	}

	/** Ends CreteOS's launch: nothing streams */
	private fun finishQuietly()
	{
		done = true
		CreteOS.reportSession(this, token, false)
		finish()
		overridePendingTransition(0, 0)
	}

	// Nothing of this window shows: the buttons are CreteOS's cover's, and holding B cancels as on it
	override fun dispatchKeyEvent(event: KeyEvent): Boolean
	{
		when(event.keyCode)
		{
			KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> return super.dispatchKeyEvent(event)
			KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE ->
				if(event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
				{
					handler.removeCallbacks(cancelHold)
					handler.postDelayed(cancelHold, CANCEL_HOLD_MS)
				}
				else if(event.action == KeyEvent.ACTION_UP)
					handler.removeCallbacks(cancelHold)
		}
		return true
	}

	override fun dispatchGenericMotionEvent(event: MotionEvent) = true
	override fun dispatchTouchEvent(event: MotionEvent) = true

	@Deprecated("Back is part of holding B")
	override fun onBackPressed() {}
}

/** CreteOS's intent for this screen; [Context] is CreteOS's own (same package) */
fun creteConnectIntent(context: Context) = Intent(context, CreteConnectActivity::class.java)
