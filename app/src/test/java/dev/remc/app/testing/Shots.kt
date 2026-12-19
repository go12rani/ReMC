package dev.remc.app.testing

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/** Screenshots of real Activities rendered by Robolectric's native graphics (for eyeballing layouts off-device). */
object Shots {
    val dir: File get() = File(System.getProperty("remc.shots")?.ifEmpty { null } ?: "build/shots").apply { mkdirs() }

    fun idle(seconds: Long = 0) {
        val l = shadowOf(Looper.getMainLooper())
        if (seconds > 0) l.idleFor(Duration.ofSeconds(seconds)) else l.idle()
    }

    fun take(a: Activity, name: String): File {
        idle()
        val v = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return File(dir, "$name.png").also { f -> f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    /** First view (depth-first) whose text is exactly [text]. */
    fun View.byText(text: String): View? = when {
        this is TextView && this.text.toString() == text -> this
        this is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).byText(text) }
        else -> null
    }

    /** Clicks the view showing [text], or its nearest ancestor that handles clicks (e.g. a header row). */
    fun Activity.click(text: String) {
        var v: View = window.decorView.byText(text) ?: error("no view with text '$text'")
        while (!v.hasOnClickListeners() && v.parent is View) v = v.parent as View
        v.performClick()
        idle()
    }

    /** All visible text, for asserting what the user would read. */
    fun View.allText(): String = when {
        visibility != View.VISIBLE -> ""
        this is TextView -> text.toString() + "\n"
        this is ViewGroup -> (0 until childCount).joinToString("") { getChildAt(it).allText() }
        else -> ""
    }
}
