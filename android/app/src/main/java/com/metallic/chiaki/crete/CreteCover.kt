// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.crete

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup

/**
 * Built into CreteOS: a stream CreteOS started belongs to CreteOS's launch cover until its first video frame, as with
 * the built-in GeForce NOW and Moonlight V+.
 *
 * - **See-through until the first frame**, so CreteOS's own cover (in the CreteOS window beneath) is all the player
 *   sees, not Momiji's connecting screen. This takes a see-through theme (Theme.CreteRemotePlayStream, Android 11+),
 *   a transparent window background, content alpha 0, and translucent video surfaces (an opaque SurfaceView gets a
 *   black background layer from Android that no alpha hides).
 * - **Holding B (or Back/Esc) for 1.2 s cancels** while CreteOS still shows its cover (asked once a second), as on
 *   CreteOS's own cover. While nothing of this window shows it takes every button; after the first frame buttons go to
 *   the console and only a long B hold is watched.
 */
class CreteCover(private val activity: Activity, private val onCancel: () -> Unit)
{
	companion object
	{
		private const val TAG = "CreteCover"
		/** CreteOS's cover: 1.2 s */
		private const val CANCEL_HOLD_MS = 1_200L
		/** Never stay invisible when a stream never draws */
		private const val SAFETY_MS = 45_000L
		private const val ASK_EVERY_MS = 1_000L
		private const val COVER_SAFETY_MS = 200_000L

		/** Whether [activity]'s theme makes its window see-through */
		fun isTranslucent(activity: Activity): Boolean
		{
			val values = activity.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
			return try { values.getBoolean(0, false) } finally { values.recycle() }
		}
	}

	/** Nothing of this window shows yet */
	var active = false
		private set
	/** CreteOS's launch cover is up */
	private var covered = false
	/** Every button and stick is the cover's */
	val blocksInput get() = active

	private val handler = Handler(Looper.getMainLooper())
	private val content: View get() = activity.findViewById(android.R.id.content)
	private var windowBackground: Drawable? = null
	private var lastKey = ""
	private val cancelHold = Runnable { if(active || covered) cancel() }
	private val safety = Runnable { end() }
	private val coverSafety = Runnable { uncover() }
	private val askCover = Runnable { askCreteOsCover() }

	/** [creteStart]: CreteOS started this stream and its cover is beneath. Otherwise the window turns opaque now. */
	fun begin(creteStart: Boolean)
	{
		if(!creteStart || !CreteOS.built)
		{
			if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isTranslucent(activity))
				activity.setTranslucent(false)
			return
		}
		covered = true
		handler.postDelayed(askCover, ASK_EVERY_MS)
		handler.postDelayed(coverSafety, COVER_SAFETY_MS)
		if(Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !isTranslucent(activity))
			return
		active = true
		windowBackground = activity.window.decorView.background
		activity.window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
		content.alpha = 0f
		surfaces(content).forEach {
			it.holder.setFormat(PixelFormat.TRANSLUCENT)
			it.alpha = 0f
		}
		handler.postDelayed(safety, SAFETY_MS)
	}

	/** The first video frame is on screen (or the stream is going): show this window */
	fun end()
	{
		if(!active)
			return
		Log.i(TAG, "First frame: the stream shows")
		active = false
		handler.removeCallbacks(safety)
		content.alpha = 1f
		surfaces(content).forEach { it.alpha = 1f }
		activity.window.setBackgroundDrawable(windowBackground ?: ColorDrawable(Color.BLACK))
		windowBackground = null
		if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
			activity.setTranslucent(false)
	}

	/** True when the key is taken here: everything but volume while nothing of this window shows */
	fun onKey(event: KeyEvent): Boolean
	{
		if(!active && !covered)
			return false
		// One event can come twice (a view's hand-off, then the activity's dispatch)
		val key = "${event.deviceId}/${event.keyCode}/${event.action}/${event.repeatCount}/${event.eventTime}"
		if(key == lastKey)
			return active
		lastKey = key
		when(event.keyCode)
		{
			KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> return false
			KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE ->
			{
				if(event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
				{
					handler.removeCallbacks(cancelHold)
					handler.postDelayed(cancelHold, CANCEL_HOLD_MS)
				}
				else if(event.action == KeyEvent.ACTION_UP)
					handler.removeCallbacks(cancelHold)
			}
		}
		return active
	}

	fun release()
	{
		handler.removeCallbacksAndMessages(null)
		active = false
		covered = false
	}

	private fun uncover()
	{
		if(!covered)
			return
		covered = false
		handler.removeCallbacks(askCover)
		handler.removeCallbacks(coverSafety)
		handler.removeCallbacks(cancelHold)
	}

	private fun surfaces(view: View): List<SurfaceView> = when(view)
	{
		is SurfaceView -> listOf(view)
		is ViewGroup -> (0 until view.childCount).flatMap { surfaces(view.getChildAt(it)) }
		else -> emptyList()
	}

	private fun askCreteOsCover()
	{
		if(!covered || activity.isFinishing)
			return
		CreteOS.ordered(activity, Intent(CreteOS.ACTION_COVER)) { up ->
			if(up) handler.postDelayed(askCover, ASK_EVERY_MS) else uncover()
		}
	}

	/**
	 * CreteOS cancels its launch; this stream closes either way. A Remote Play stream that closes leaves the console as
	 * it was (the game keeps running on it), so closing is the cancel here.
	 */
	private fun cancel()
	{
		Log.i(TAG, "B held on CreteOS's cover: cancelling")
		CreteOS.ordered(activity, Intent(CreteOS.ACTION_CANCEL_LAUNCH)) { }
		uncover()
		onCancel()
	}
}
