package com.ypingfa.voiceagent

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var input: EditText
    private lateinit var btnListen: Button
    private lateinit var btnPower: Button
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 24)
        }

        val title = TextView(this).apply {
            text = "随声 v2.11"
            textSize = 22f
            setPadding(0, 0, 0, 16)
        }
        status = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, 16)
        }

        val btnAccess = Button(this).apply {
            text = "1. 开启无障碍服务（系统设置里找「随声」）"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val btnPerm = Button(this).apply {
            text = "2. 申请麦克风 / 通知权限"
            setOnClickListener { requestPerms() }
        }
        btnListen = Button(this).apply {
            text = "3. 启动监听服务（保持常驻）"
            setOnClickListener { toggleListen() }
        }
        btnPower = Button(this).apply {
            setOnClickListener {
                val on = !powerSaveOn()
                getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("power_save", on).apply()
                refreshStatus()
            }
        }

        input = EditText(this).apply {
            hint = "测试一句，如：搜索车厘子 / 返回 / 打开B站"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val btnTest = Button(this).apply {
            text = "4. 执行测试指令"
            setOnClickListener {
                if (input.text.isNotEmpty()) CommandExecutor.execute(input.text.toString())
            }
        }

        logView = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            movementMethod = ScrollingMovementMethod()
            setPadding(0, 16, 0, 0)
        }

        root.addView(title)
        root.addView(status)
        root.addView(btnAccess)
        root.addView(btnPerm)
        root.addView(btnListen)
        root.addView(btnPower)
        root.addView(input)
        root.addView(btnTest)
        root.addView(logView)
        setContentView(root)

        VoiceLog.listener = { msg -> runOnUiThread { logView.append(msg + "\n") } }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        VoiceLog.listener = null
        super.onDestroy()
    }

    private fun refresh() {
        refreshStatus()
        logView.text = VoiceLog.dump()
    }

    private fun refreshStatus() {
        val acc = VoiceAccessService.instance != null
        val ls = ListenService.running
        val hint = if (acc) "" else "\n（系统里已开启却显示未连接：把「随声」开关关一下再开，或重启手机）"
        status.text = "无障碍：${if (acc) "已连接" else "未连接"}    监听服务：${if (ls) "运行中（连续聆听）" else "未启动"}$hint"
        btnListen.text = if (ls) "3. 停止监听（当前在听）" else "3. 启动监听（打开即持续听）"
        btnPower.text = if (powerSaveOn()) "5. 省电模式：开（熄屏暂停，亮屏/充电恢复）" else "5. 省电模式：关（熄屏也听）"
    }

    private fun powerSaveOn(): Boolean =
        getSharedPreferences("settings", MODE_PRIVATE).getBoolean("power_save", true)

    private fun toggleListen() {
        if (ListenService.running) {
            stopService(Intent(this, ListenService::class.java))
            ListenService.running = false
            VoiceLog.add("监听已停止")
            refresh()
        } else {
            startListen()
        }
    }

    private fun requestPerms() {
        val need = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 100)
    }

    private fun startListen() {
        requestPerms()
        val i = Intent(this, ListenService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        logView.postDelayed({ refresh() }, 800)
    }
}
