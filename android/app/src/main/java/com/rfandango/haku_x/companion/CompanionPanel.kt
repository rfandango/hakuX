package com.rfandango.haku_x.companion

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.XboxDisc
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The running game's companion on a second screen (an AYN Thor's lower one): its map, gauges and counters, read from its
 * memory. It is there only while a game that has one is being played; for any other game, and in menus and films after a few
 * seconds, the second screen stays what it was. UI thread.
 */
internal class CompanionPanel(private val activity: Activity, private val disc: () -> Uri?) {
  private val handler = Handler(Looper.getMainLooper())
  private val displays = activity.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
  private val prefs = AppPrefs(activity)
  private val memory = GuestMemory(GuestBridge::nativeReadPage)

  private var reader: GameReader? = null
  private var gauges: GameGauges? = null
  private var pictures = Pictures(emptyMap())
  private var textures: Map<String, GuestPicture>? = null
  private var scenes: ((XboxDisc, Int) -> Map<String, Bitmap>)? = null
  private var scene = 0
  private var frame = GamePanelFrame()
  private var next = GamePanelFrame()
  private var lastReading = 0L
  private var window: Window? = null

  /** The title that runs has no companion, and the process runs only one. */
  private var none = false

  private val words = object : CompanionWords {
    override val tapZoom = activity.getString(R.string.companion_tap_zoom)
    override val holdPin = activity.getString(R.string.companion_hold_pin)
    override val holdClear = activity.getString(R.string.companion_hold_clear)
    override val tapUnits = activity.getString(R.string.companion_tap_units)
    override var miles = prefs.companionMiles ?: (Resources.getSystem().configuration.locales.get(0)?.country in MILES)
      private set

    override fun toggleMiles() {
      miles = !miles
      prefs.companionMiles = miles
    }
  }

  private val tick = object : Runnable {
    override fun run() {
      val soon = poll()
      if (!none) handler.postDelayed(this, if (soon) TICK_MS else IDLE_MS)
    }
  }

  /** The game is in front, with the setting on. */
  fun start() {
    handler.removeCallbacks(tick)
    if (none) return
    handler.post(tick)
  }

  fun stop() {
    handler.removeCallbacks(tick)
    close()
  }

  private fun close() {
    window?.dismiss()
    window = null
  }

  /** Takes the next reading. False when there is no hurry for another one. */
  private fun poll(): Boolean {
    val reader = reader ?: return find()
    val gauges = gauges ?: return false
    val now = SystemClock.uptimeMillis()
    memory.begin()
    next.values.fill(0)
    if (!reader.read(memory, next)) {
      // A short scene change or a state load keeps the last reading on the screen.
      if (window != null && now - lastReading > HOLD_MS) {
        gauges.reset()
        close()
      }
      return window != null
    }
    lastReading = now
    var changed = !next.values.contentEquals(frame.values)
    frame = next.also { next = frame }
    if (gauges.sample(frame, now)) changed = true
    reader.textures?.takeIf { it !== textures }?.let { found ->
      textures = found
      makePictures(gauges, From.Memory) { fromMemory(gauges, found) }
    }
    loadScene(gauges, frame[Field.Scene])
    if (window?.isShowing != true) open()
    if (changed) window?.view?.invalidate()
    return window != null
  }

  /** Looks which game runs, until one does. */
  private fun find(): Boolean {
    val title = GuestBridge.nativeTitle()
    if (title == 0L) return false
    val found = PanelGame.of(title)
    if (found == null) {
      Log.i(TAG, "no companion for title %08x built %08x".format((title ushr 32).toInt(), title.toInt()))
      none = true
      return false
    }
    Log.i(TAG, "companion: $found")
    reader = found.reader()
    gauges = found.gauges(words)
    loadPictures(found, gauges!!)
    return true
  }

  /** Where some of the page's pictures are from. Each kind is replaced as a whole. */
  private enum class From { Disc, Scene, Memory }

  /** Makes the pictures, one after the other: they take much memory. Its thread goes when there is nothing to do. */
  private val worker = ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "CompanionPictures") }
    .apply { allowCoreThreadTimeOut(true) }

  // Of the worker only: the pictures in the page's colours, and those out of the memory by what they were made of.
  private val made = HashMap<From, Map<String, Bitmap>>()
  private var known = emptyMap<GuestPicture, Bitmap>()

  private fun loadPictures(game: PanelGame, gauges: GameGauges) {
    makePictures(gauges, From.Disc) { fromDisc(gauges) { game.pictures(it) } }
    scenes = game.scenes
  }

  /** Sees to the pictures of the part of the world with this number, in a game that has some for each. */
  private fun loadScene(gauges: GameGauges, number: Int) {
    val scenes = scenes ?: return
    // Without a place on a map the last one stays, for the next one is mostly the same.
    if (number == 0 || number == scene) return
    scene = number
    makePictures(gauges, From.Scene) { emptyMap() }
    makePictures(gauges, From.Scene) { fromDisc(gauges) { scenes(it, number) } }
  }

  private fun fromDisc(gauges: GameGauges, read: (XboxDisc) -> Map<String, Bitmap>): Map<String, Bitmap>? {
    val uri = disc() ?: return null
    return XboxDisc.openOrThrow(activity.applicationContext, uri, read)?.mapValues { (name, image) -> recoloured(gauges, name, image) }
  }

  private fun fromMemory(gauges: GameGauges, found: Map<String, GuestPicture>): Map<String, Bitmap> {
    val ready = found.mapValues { (name, picture) -> known[picture] ?: recoloured(gauges, name, picture.image(name).bitmap()) }
    known = found.entries.associate { (name, picture) -> picture to ready.getValue(name) }
    return ready
  }

  private fun recoloured(gauges: GameGauges, name: String, image: Bitmap): Bitmap {
    val pixels = IntArray(image.width * image.height)
    image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
    gauges.recolour(name, pixels)
    return Bitmap.createBitmap(pixels, image.width, image.height, Bitmap.Config.ARGB_8888)
  }

  /** Replaces the page's pictures of one kind with what [read] gives. */
  private fun makePictures(gauges: GameGauges, from: From, read: () -> Map<String, Bitmap>?) = worker.execute {
    try {
      val began = SystemClock.uptimeMillis()
      val before = made.put(from, read() ?: return@execute).orEmpty()
      val fresh = made.getValue(from)
      if (fresh.isEmpty() && before.isEmpty()) return@execute
      val all = Pictures(gauges.pictures(From.entries.fold(emptyMap()) { all, kind -> all + made[kind].orEmpty() }))
      val names = fresh.filter { (name, image) -> before[name] !== image }.keys.sorted()
      Log.i(TAG, "companion: $from $names in ${SystemClock.uptimeMillis() - began} ms")
      handler.post {
        pictures = all
        window?.view?.invalidate()
      }
    } catch (e: Throwable) {
      // Out of memory included: the page draws plain shapes without its pictures.
      Log.w(TAG, "companion: the game's pictures couldn't be read", e)
    }
  }

  private fun open() {
    close()
    val own = activity.window.decorView.display?.displayId ?: Display.DEFAULT_DISPLAY
    val display = displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
      .firstOrNull { it.displayId != own && it.state != Display.STATE_OFF } ?: return
    try {
      window = Window(display).also { it.show() }
    } catch (e: WindowManager.InvalidDisplayException) {
      Log.w(TAG, "companion: the second screen is gone", e)
      window = null
    }
  }

  private inner class Window(display: Display) : Presentation(activity, display) {
    val view = PageView(context)

    override fun onCreate(savedInstanceState: Bundle?) {
      super.onCreate(savedInstanceState)
      setCancelable(false)
      // A touch here must not take the input focus from the game: it would lose the controller.
      window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      setContentView(view)
      window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
      window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
      if (android.os.Build.VERSION.SDK_INT >= 30) {
        window?.setDecorFitsSystemWindows(false)
        window?.insetsController?.let {
          it.hide(WindowInsets.Type.systemBars())
          it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
      }
    }
  }

  private inner class PageView(context: Context) : View(context) {
    private var fit = GamePanelFit(0, 0)
    private val pen = Pen()
    private var touch: Touch? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
      fit = GamePanelFit(w, h)
    }

    override fun onDraw(canvas: Canvas) {
      val gauges = gauges ?: return
      canvas.save()
      canvas.translate(fit.offsetX, fit.offsetY)
      canvas.scale(fit.scale, fit.scale)
      pen.canvas = canvas
      pen.pictures = pictures
      pen.left = fit.left
      pen.top = fit.top
      pen.right = fit.right
      pen.bottom = fit.bottom
      pen.places.clear()
      with(gauges) {
        pen.ground()
        pen.draw(frame)
      }
      canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> touch = Touch(event.x, event.y, ViewConfiguration.get(context).scaledTouchSlop)
        MotionEvent.ACTION_MOVE -> touch?.at(event.x, event.y)
        MotionEvent.ACTION_CANCEL -> touch = null
        MotionEvent.ACTION_UP -> if (touch?.at(event.x, event.y) == true) {
          val held = event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
          if (pen.tap(fit.x(event.x), fit.y(event.y), held)) invalidate()
        }
      }
      return true
    }
  }

  private companion object {
    const val TAG = "hakuX-companion"
    const val TICK_MS = 33L
    const val IDLE_MS = 500L

    /** The page stays up this long without a valid reading. */
    const val HOLD_MS = 3000L

    /** Where road speed is in miles: the first choice of unit. */
    val MILES = setOf("US", "GB", "LR", "IM", "JE", "GG", "PR", "VI", "KY", "BS", "BZ")
  }
}
