package com.ypingfa.voiceagent

import android.net.Uri

/** 简单的内存日志，MainActivity 里显示最近 200 条 */
object VoiceLog {
    private val lines = ArrayDeque<String>()
    @Volatile
    var listener: ((String) -> Unit)? = null

    fun add(msg: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA)
            .format(java.util.Date()) + "  " + msg
        synchronized(lines) {
            lines.addLast(t)
            while (lines.size > 200) lines.removeFirst()
        }
        listener?.invoke(t)
    }

    fun dump(): String = synchronized(lines) { lines.joinToString("\n") }
}

sealed class VoiceCommand {
    object Back : VoiceCommand()
    object Home : VoiceCommand()
    object Recents : VoiceCommand()
    object SwipeUp : VoiceCommand()      // 内容往下翻 = 手指向上滑
    object SwipeDown : VoiceCommand()    // 内容往上翻
    object PlayPause : VoiceCommand()
    object Next : VoiceCommand()
    object Previous : VoiceCommand()
    object AppHome : VoiceCommand()      // 当前 App 的首页（B站底部“首页”/飞书“消息”）
    object VolumeUp : VoiceCommand()
    object VolumeDown : VoiceCommand()
    data class OpenApp(val name: String) : VoiceCommand()
    data class Search(val query: String) : VoiceCommand()
    data class TypeText(val text: String) : VoiceCommand()
    data class Click(val text: String) : VoiceCommand()
    object Unknown : VoiceCommand() {
        override fun toString() = "Unknown"
    }
}

/** 规则解析：宽松匹配（ASR 会有口水词、空格和近音字） */
object VoiceCommandParser {
    private val punct = Regex("[\\s，。,.!?！？、]")
    private val fillerPrefix = Regex("^(你好|那么|那你|你|那|能|发|请|帮我|麻烦|喂|嗯|啊|呀|那个|我要|我想|给我|快|一下|一下子)+")

    fun parse(raw: String): VoiceCommand {
        var text = raw.replace(punct, "")
        text = text.replace(fillerPrefix, "")
        if (text.isEmpty()) return VoiceCommand.Unknown

        // 1. 全局
        if (text.contains("返回") || text.contains("后退") || text.contains("退后")) return VoiceCommand.Back
        if (text.contains("回桌面") || text.contains("回主页") || text == "桌面" || text == "主页") return VoiceCommand.Home
        if (text.contains("最近任务") || text.contains("多任务")) return VoiceCommand.Recents
        if (text == "首页" || Regex("(回到|回|去|到)首页").containsMatchIn(text) ||
            text.contains("b站首页") || text.contains("飞书首页")) return VoiceCommand.AppHome

        // 2. 翻页 / 切换视频（先于“下一集”，且用 contains 容忍口水词）
        if (Regex("下一页|下一屏|下翻|往下|翻页|下一个视频|下个视频|下一个|下一条|换一个|换下个|向下滑|往下滑|下滑|下移|往下滚").containsMatchIn(text)) return VoiceCommand.SwipeUp
        if (Regex("上一页|上一屏|上翻|往上|上一个|上一条|上个视频|向上滑|往上滑|上滑|上移|往上滚").containsMatchIn(text)) return VoiceCommand.SwipeDown

        // 3. 媒体
        if (Regex("重播|重新播放|从头播放|重新看").containsMatchIn(text)) return VoiceCommand.Click("重播")
        if (text.contains("暂停") || text.contains("播放")) return VoiceCommand.PlayPause
        if (Regex("下一集|下一首|下一曲").containsMatchIn(text)) return VoiceCommand.Next
        if (Regex("上一集|上一首|上一曲").containsMatchIn(text)) return VoiceCommand.Previous

        // 4. 音量
        if (text.contains("大声") || text.contains("音量大") || text.contains("大点")) return VoiceCommand.VolumeUp
        if (text.contains("小声") || text.contains("音量小") || text.contains("小点")) return VoiceCommand.VolumeDown

        // 5. 打开 App（含 ASR 误识别别名）
        val bili = Regex("b站|bilibili|哔哩|小破站|备战|毕站", RegexOption.IGNORE_CASE).containsMatchIn(text)
        val feishu = Regex("飞书|飞速|非飞速|肥书|lark|feishu", RegexOption.IGNORE_CASE).containsMatchIn(text)
        if (bili) return VoiceCommand.OpenApp("bili")
        if (feishu) return VoiceCommand.OpenApp("feishu")
        if (text.startsWith("打开") || text.startsWith("启动")) {
            val what = text.substring(2)
            // 不是 App 名就当成“按标题点开屏幕上的条目”（如：打开梁文峰参加大会 / 打开五学）
            if (what.isNotEmpty()) return VoiceCommand.Click(what)
        }
        if (text.startsWith("点开") && text.length > 2) return VoiceCommand.Click(text.removePrefix("点开"))

        // 6. 搜索（顺序要在“打开”之后，避免“打开B站搜索xx”被吃掉）
        val si = text.indexOf("搜索")
        if (si >= 0) {
            val q = text.substring(si + 2)
            if (q.isNotEmpty()) return VoiceCommand.Search(q)
        }
        if ((text.startsWith("搜") || text.startsWith("查")) && text.length > 1) {
            return VoiceCommand.Search(text.substring(1))
        }

        // 7. B站/飞书 常用按钮（点赞/投币/收藏/分享/关注/弹幕/全屏/倍速 + 飞书底部 Tab）
        val btn = when {
            Regex("不喜欢|踩一下").containsMatchIn(text) -> "不喜欢"
            Regex("点赞|点个赞|赞一下").containsMatchIn(text) -> "点赞"
            text.contains("投币") -> "投币"
            text.contains("收藏") -> "收藏"
            text.contains("分享") -> "分享"
            text.contains("关注") -> "关注"
            text.contains("弹幕") -> "弹幕"
            Regex("退出全屏|取消全屏").containsMatchIn(text) -> "退出全屏"
            text.contains("全屏") -> "全屏"
            text.contains("倍速") -> "倍速"
            text.contains("发送") -> "发送"
            text.contains("刷新") -> "刷新"
            text.contains("评论") -> "评论"
            else -> null
        }
        if (btn != null) return VoiceCommand.Click(btn)
        val tab = listOf("消息", "文档", "日历", "日程", "通讯录", "工作台", "邮箱")
            .firstOrNull { text.contains(it) }
        if (tab != null) return VoiceCommand.Click(tab)

        // 8. 输入 / 点击
        if (text.startsWith("输入")) {
            val t = text.removePrefix("输入")
            if (t.isNotEmpty()) return VoiceCommand.TypeText(t)
        }
        if (text.startsWith("打字")) {
            val t = text.removePrefix("打字")
            if (t.isNotEmpty()) return VoiceCommand.TypeText(t)
        }
        if (text.startsWith("点击")) {
            val t = text.removePrefix("点击")
            if (t.isNotEmpty()) return VoiceCommand.Click(t)
        }
        if (text.startsWith("点") && text.length > 1) return VoiceCommand.Click(text.removePrefix("点"))

        return VoiceCommand.Unknown
    }
}

/** 执行：把命令落到 AccessibilityService 的能力上 */
object CommandExecutor {
    private const val BILI = "tv.danmaku.bili"
    private const val FEISHU = "com.ss.android.lark"
    private val noiseRegex = Regex("^[嗯啊哦呃额没唔呢吧呀哈嘿哎唉]+$")

    fun execute(raw: String) {
        val cmd = VoiceCommandParser.parse(raw)
        // 纯语气词/杂音识别结果不刷日志
        val clean = raw.replace(Regex("[\\s，。,.!?！？、]"), "")
        if (cmd == VoiceCommand.Unknown && clean.isNotEmpty() && noiseRegex.matches(clean)) return
        VoiceLog.add("听到「$raw」 -> $cmd")
        val svc = VoiceAccessService.instance
        if (svc == null) {
            VoiceLog.add("无障碍服务没连上，请先到设置里打开")
            return
        }
        when (cmd) {
            VoiceCommand.Back -> { svc.back(); VoiceLog.add("已执行：返回") }
            VoiceCommand.Home -> { svc.home(); VoiceLog.add("已执行：回桌面") }
            VoiceCommand.Recents -> { svc.recents(); VoiceLog.add("已执行：最近任务") }
            VoiceCommand.SwipeUp -> { svc.swipeUp(); VoiceLog.add("已执行：下一个/翻页") }
            VoiceCommand.SwipeDown -> { svc.swipeDown(); VoiceLog.add("已执行：上一个/翻页") }
            VoiceCommand.PlayPause -> { svc.playPause(); VoiceLog.add("已执行：播放/暂停") }
            VoiceCommand.Next -> { svc.nextEpisode(); VoiceLog.add("已执行：下一集") }
            VoiceCommand.Previous -> { svc.prevEpisode(); VoiceLog.add("已执行：上一集") }
            VoiceCommand.AppHome -> appHome(svc)
            VoiceCommand.VolumeUp -> { svc.volumeUp(); VoiceLog.add("已执行：音量+") }
            VoiceCommand.VolumeDown -> { svc.volumeDown(); VoiceLog.add("已执行：音量-") }
            is VoiceCommand.OpenApp -> openApp(svc, cmd.name)
            is VoiceCommand.Search -> search(svc, cmd.query)
            is VoiceCommand.TypeText -> svc.typeText(cmd.text)
            is VoiceCommand.Click -> {
                val labels = when (cmd.text) {
                    "点赞" -> listOf("点赞", "喜欢", "赞")
                    "投币" -> listOf("投币", "硬币")
                    "收藏" -> listOf("收藏", "收藏夹")
                    "关注" -> listOf("关注")
                    "弹幕" -> listOf("弹幕", "弹幕开关")
                    "全屏" -> listOf("全屏", "横屏")
                    "退出全屏" -> listOf("退出全屏", "取消全屏", "缩小")
                    "重播" -> listOf("重播", "重新播放", "从头播放")
                    else -> listOf(cmd.text)
                }
                var ok = false
                for (l in labels) {
                    if (svc.clickByText(l)) {
                        ok = true
                        break
                    }
                }
                if (ok) VoiceLog.add("已点击：${cmd.text}")
                else VoiceLog.add("没找到按钮：${cmd.text}")
            }
            VoiceCommand.Unknown -> VoiceLog.add("没听懂，换句话")
        }
    }

    private fun appHome(svc: VoiceAccessService) {
        when (svc.currentPackage()) {
            BILI -> {
                if (svc.clickByText("首页")) VoiceLog.add("已执行：B站首页")
                else VoiceLog.add("没找到 B 站“首页”按钮（可能不在主界面）")
            }
            FEISHU -> {
                if (svc.clickByText("消息")) VoiceLog.add("已执行：飞书首页（消息）")
                else VoiceLog.add("没找到飞书“消息”按钮")
            }
            else -> {
                svc.home()
                VoiceLog.add("已执行：回桌面（当前不在 B 站/飞书）")
            }
        }
    }

    private fun openApp(svc: VoiceAccessService, name: String) {
        val n = name.lowercase()
        val pkg = when {
            n.contains("b站") || n.contains("bili") || n.contains("哔哩") || n.contains("小破站") -> BILI
            n.contains("飞书") || n.contains("lark") || n.contains("feishu") -> FEISHU
            else -> null
        }
        if (pkg == null) {
            VoiceLog.add("暂只支持 B 站 / 飞书，别的 App 先手动开")
            return
        }
        // B 站：手机版 / 平板 HD 版都试；华为上 getLaunchIntentForPackage 可能返回 null，最后用深链兜底
        if (pkg == BILI) {
            for (p in listOf("tv.danmaku.bili", "tv.danmaku.bilibilihd")) {
                if (svc.openApp(p)) {
                    VoiceLog.add("已打开：B站（$p）")
                    return
                }
            }
            if (svc.openUri("bilibili://home")) {
                VoiceLog.add("已打开：B站（深链）")
                return
            }
            VoiceLog.add("没找到 B 站（手机版/HD 版），请确认已安装")
            return
        }
        if (!svc.openApp(pkg)) VoiceLog.add("没找到这个 App：$name")
    }

    private fun search(svc: VoiceAccessService, query: String) {
        // 在飞书里搜飞书；其余情况（B 站、桌面、本 App）都直接走 B 站深链
        if (svc.currentPackage() == FEISHU) {
            if (!svc.searchGeneric(query)) VoiceLog.add("飞书搜索失败：当前页面没找到输入框")
            return
        }
        if (svc.openUri("bilibili://search?keyword=" + Uri.encode(query))) {
            VoiceLog.add("B站搜索：$query")
            return
        }
        if (!svc.searchGeneric(query)) VoiceLog.add("搜索失败：当前页面没找到输入框")
    }
}
