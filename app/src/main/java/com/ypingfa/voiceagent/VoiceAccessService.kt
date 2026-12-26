package com.ypingfa.voiceagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 无障碍服务：手势 / 全局操作 / 媒体键 / 打开 App / 找控件填字。
 * 触发：由 ListenService 连续语音识别驱动（不占用音量键）。
 */
class VoiceAccessService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: VoiceAccessService? = null
        const val BILI = "tv.danmaku.bili"
        const val FEISHU = "com.ss.android.lark"
    }

    override fun onServiceConnected() {
        instance = this
        VoiceLog.add("无障碍服务已连接")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        VoiceLog.add("无障碍服务已断开")
        return super.onUnbind(intent)
    }

    // ---------------- 手势 ----------------

    fun swipeUp() = swipe(0.75f, 0.25f)    // 内容往下翻
    fun swipeDown() = swipe(0.25f, 0.75f)  // 内容往上翻

    private fun swipe(fromY: Float, toY: Float) {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val path = Path().apply {
            moveTo(cx, dm.heightPixels * fromY)
            lineTo(cx, dm.heightPixels * toY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 300))
            .build()
        dispatchGesture(gesture, null, null)
    }

    // ---------------- 全局 ----------------

    fun back() { performGlobalAction(GLOBAL_ACTION_BACK) }
    fun home() { performGlobalAction(GLOBAL_ACTION_HOME) }
    fun recents() { performGlobalAction(GLOBAL_ACTION_RECENTS) }

    // ---------------- 媒体 ----------------

    private fun mediaKey(keyCode: Int) {
        val am = getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    fun playPause() = mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    fun nextEpisode() = mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
    fun prevEpisode() = mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    fun volumeUp() {
        getSystemService(AudioManager::class.java)
            .adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
    }

    fun volumeDown() {
        getSystemService(AudioManager::class.java)
            .adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
    }

    // ---------------- 打开 App / 深链 ----------------

    fun openApp(pkg: String): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        return true
    }

    fun openUri(uri: String): Boolean {
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            false
        }
    }

    fun currentPackage(): String? = rootInActiveWindow?.packageName?.toString()

    // ---------------- 输入 / 点击 ----------------

    /** 在当前聚焦的输入框里写字 */
    fun typeText(text: String): Boolean {
        val node = findEditable() ?: findSearchNode()
        if (node == null) {
            VoiceLog.add("当前页面没找到输入框")
            return false
        }
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        VoiceLog.add(if (ok) "已输入：$text" else "输入失败（应用不支持无障碍写文字）")
        return ok
    }

    /** 通用搜索：找输入框 -> 填字 -> 回车/点“搜索” */
    fun searchGeneric(query: String): Boolean {
        val node = findEditable() ?: findSearchNode()
        if (node == null) return false
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        val entered = if (Build.VERSION.SDK_INT >= 30) {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } else false
        if (!entered) clickByText("搜索")
        VoiceLog.add("已搜索：$query")
        return true
    }

    fun clickByText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        // B站等 App 的按钮常常只有图标+数字，文案在 contentDescription 里，必须同时匹配
        val target = bfs(root) { n ->
            if (!n.isVisibleToUser) return@bfs false
            val t = (n.text?.toString() ?: "") + "|" + (n.contentDescription?.toString() ?: "")
            t.contains(text)
        } ?: return false
        var cur: AccessibilityNodeInfo? = target
        while (cur != null) {
            if (cur.isClickable) {
                cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return true
            }
            cur = cur.parent
        }
        // 没有可点击祖先时，按节点屏幕坐标点一下
        val r = android.graphics.Rect()
        target.getBoundsInScreen(r)
        if (r.width() > 0 && r.height() > 0) {
            val path = Path().apply { moveTo(r.centerX().toFloat(), r.centerY().toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
                .build()
            return dispatchGesture(gesture, null, null)
        }
        return false
    }

    private fun findEditable(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused
        return bfs(root) { it.isEditable }
    }

    private fun findSearchNode(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        return bfs(root) { n ->
            val t = (n.text?.toString() ?: "") + (n.contentDescription?.toString() ?: "")
            t.contains("搜索") && (n.isClickable || n.isEditable)
        }
    }

    private fun bfs(
        root: AccessibilityNodeInfo,
        pred: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var guard = 0
        while (q.isNotEmpty() && guard++ < 3000) {
            val n = q.removeFirst()
            if (pred(n)) return n
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { q.add(it) }
            }
        }
        return null
    }
}
