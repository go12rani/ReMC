package dev.remc.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.remc.app.server.Tuning
import dev.remc.app.ui.Palette

/** First-run guide: battery optimization exemption, heat/charging, player count for this phone's RAM. */
class GuideActivity : Activity() {
    private lateinit var batteryStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val plan = Tuning.plan(Tuning.totalRamMb(this))

        val p = Palette.of(this)

        fun text(t: String, size: Float = 14f, bold: Boolean = false) = TextView(this).apply {
            this.text = t; textSize = size; setTextColor(p.ink); setPadding(0, pad / 2, 0, pad / 4)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        batteryStatus = text("", 14f)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
            addView(text("ReMC 시작 전에 읽어주세요", 20f, true))

            addView(text("1. 꺼지지 않게 하기 (가장 중요)", 16f, true))
            addView(text("안드로이드는 백그라운드 앱을 절전으로 죽입니다. 서버가 도는 동안 꺼지지 않도록 배터리 최적화에서 ReMC를 제외하세요."))
            addView(batteryStatus)
            addView(Button(context).apply { text = "배터리 최적화 제외 요청"; setOnClickListener { requestBatteryExemption() } })
            addView(text("삼성 폰은 설정 → 배터리 → 백그라운드 사용 제한에서 ReMC를 '제한 없음/절전 예외'로 두세요. 절전 모드는 끄는 게 좋습니다."))

            addView(text("2. 발열과 배터리", 16f, true))
            addView(text("• 서버를 켜 둘 때는 충전기를 연결해 두세요. 배터리만으로는 몇 시간 못 갑니다.\n" +
                "• 케이스를 벗기고 통풍이 되는 곳에 두세요. 뜨거워지면(만지기 힘들 정도) 서버를 끄세요.\n" +
                "• 부풀거나 변형된 배터리가 있는 오래된 폰은 상시 충전하며 쓰지 마세요."))

            addView(text("3. 이 폰에서 가능한 규모", 16f, true))
            addView(text(plan.label + "\n친구가 이보다 많거나 다른 앱을 같이 쓰면 렉이 걸리거나 서버가 죽을 수 있습니다. 설정은 자동으로 맞춰집니다."))

            addView(text("4. 알아두면 좋은 것", 16f, true))
            addView(text("• 서버 파일은 파일 앱의 'ReMC 서버 파일'에서 볼 수 있습니다. 수정은 서버를 정지한 뒤에 하세요.\n" +
                "• 같은 와이파이의 친구는 화면의 접속 주소로 들어옵니다. 다른 네트워크의 친구는 관리 탭의 '외부 접속(playit.gg)'을 설정하면 들어올 수 있습니다.\n" +
                "• Minecraft EULA에 동의해야 서버가 시작됩니다(대시보드에서 동의)."))

            addView(Button(context).apply {
                text = "확인했어요"
                setOnClickListener {
                    getSharedPreferences("remc", Context.MODE_PRIVATE).edit().putBoolean(PREF_DONE, true).apply()
                    finish()
                }
            })
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(p.page); addView(root) })
    }

    override fun onResume() { super.onResume(); refreshBattery() }

    private fun ignoring() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun refreshBattery() {
        batteryStatus.text = if (ignoring()) "상태: ✅ 배터리 최적화 제외됨" else "상태: ⚠ 아직 제외되지 않음"
    }

    private fun requestBatteryExemption() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    companion object {
        const val PREF_DONE = "guide_done"
        fun batteryOk(a: Activity) = a.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(a.packageName)
        fun done(a: Activity) = a.getSharedPreferences("remc", Context.MODE_PRIVATE).getBoolean(PREF_DONE, false)
    }
}
