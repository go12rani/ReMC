package dev.remc.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import dev.remc.app.server.Instances
import dev.remc.app.server.ServerManager
import dev.remc.app.server.State
import dev.remc.app.ui.Dot
import dev.remc.app.ui.Palette
import dev.remc.app.ui.card
import dev.remc.app.ui.dp
import dev.remc.app.ui.label

/** List of servers (one folder each): select, game settings, type/version/rename/delete. */
class ServersActivity : Activity() {
    private lateinit var p: Palette
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Palette.of(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(p.page)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(20), dp(16), dp(24))
                addView(label("서버 목록", 22f, p.ink, bold = true))
                addView(label("서버마다 폴더와 월드가 따로 있습니다. 한 번에 하나만 실행됩니다.", 13f, p.ink2))
                addView(list)
                addView(Button(context).apply {
                    text = "+ 새 서버 만들기"
                    setOnClickListener { startActivity(Intent(context, ServerEditActivity::class.java)) }
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            })
        })
    }

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        list.removeAllViews()
        val mgr = ServerManager.get(this)
        val active = Instances.active(this)
        val all = Instances.list(this)
        if (all.isEmpty()) list.addView(label("아직 서버가 없습니다. 아래 버튼으로 만드세요.", 15f, p.ink).apply { setPadding(0, dp(16), 0, 0) })
        for (i in all) {
            val running = mgr.state != State.STOPPED && mgr.current?.dir == i.dir
            val c = card(p).apply {
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(label(i.name, 17f, p.ink, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                    if (running || i.dir == active?.dir) {
                        addView(Dot(context).apply { color = if (running) p.good else p.accent }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(6) })
                        addView(label(if (running) "실행 중" else "선택됨", 13f, p.ink))
                    }
                })
                addView(label(i.label, 14f, p.ink2))
                addView(LinearLayout(context).apply {
                    addView(Button(context).apply {
                        text = "선택"; isEnabled = i.dir != active?.dir
                        setOnClickListener {
                            if (mgr.state != State.STOPPED) return@setOnClickListener toast("실행 중인 서버를 먼저 정지하세요")
                            Instances.setActive(this@ServersActivity, i); finish()
                        }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(Button(context).apply {
                        text = "게임 설정"
                        setOnClickListener { startActivity(Intent(context, GameSettingsActivity::class.java).putExtra("name", i.name)) }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(Button(context).apply {
                        text = "종류·버전"
                        setOnClickListener { startActivity(Intent(context, ServerEditActivity::class.java).putExtra("name", i.name)) }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                })
            }
            list.addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
