package dev.remc.app.server

import android.content.Context
import java.security.SecureRandom

/** App-wide preferences (SharedPreferences "remc", shared with GuideActivity). */
object Settings {
    private fun p(ctx: Context) = ctx.getSharedPreferences("remc", Context.MODE_PRIVATE)

    // EULA consent is the user's, not the world's: once accepted it is written into each server folder at launch.
    fun eula(ctx: Context) = p(ctx).getBoolean("eula", false)
    fun acceptEula(ctx: Context) = p(ctx).edit().putBoolean("eula", true).apply()

    fun active(ctx: Context): String? = p(ctx).getString("active", null)
    fun setActive(ctx: Context, name: String) = p(ctx).edit().putString("active", name).apply()

    // ---- RCON (written into server.properties at launch, see ServerManager) ----
    fun rconEnabled(ctx: Context) = p(ctx).getBoolean("rcon", false)
    fun setRconEnabled(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("rcon", v).apply()
    fun rconPassword(ctx: Context): String = p(ctx).getString("rcon_pw", null) ?: newRconPassword(ctx)
    fun newRconPassword(ctx: Context): String = randomPassword(16).also { p(ctx).edit().putString("rcon_pw", it).apply() }
    const val RCON_PORT = 25575

    // ---- LAN web panel ----
    fun webEnabled(ctx: Context) = p(ctx).getBoolean("web", false)
    fun setWebEnabled(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("web", v).apply()
    fun webPassword(ctx: Context): String = p(ctx).getString("web_pw", null) ?: newWebPassword(ctx)
    fun newWebPassword(ctx: Context): String = randomPassword(10).also { p(ctx).edit().putString("web_pw", it).apply() }
    const val WEB_PORT = 8080

    private const val ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"   // no 0/O/1/l/I
    private val rnd = SecureRandom()
    fun randomPassword(n: Int) = String(CharArray(n) { ALPHABET[rnd.nextInt(ALPHABET.length)] })
}
