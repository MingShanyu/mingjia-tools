package com.xiaozhou.yuanzheng

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

// 国服刀剑乱舞（游族）的包名，点通知直接跳这里
const val GAME_PKG = "com.youzu.djlw"

// 数据口径（别算反）：data.js 的 r 数组存的是【大成功】满成值，
// 成功值 = Math.round(r / 1.5)。审神者经验大成功 ×2，刀剑经验不变。
data class Res(val name: String, val big: Int) {
    val ok: Int get() = (big / 1.5).roundToInt()
}

data class Team(
    val no: Int,
    val place: String,
    val code: String,
    val chapter: String,
    val minutes: Int,
    val dueAt: Long,            // 到点的绝对时刻（毫秒）；-1 = 未安排
    val res: List<Res>,
    val f: Int,
    val exp: Pair<Int, Int>,
) {
    val arranged: Boolean get() = dueAt > 0
}

/**
 * 1.0.12f：待机 ≠ 未安排。
 * 面板读到「待机中」或校准页「存为待机」写的都是 place＝「在家 · 待机」、dueAt＝-1。
 * 界面靠这个分家：待机队不显示倒计时、不写「还没安排远征」。
 */
val Team.isIdle: Boolean get() = !arranged && place == "在家 · 待机"

/**
 * 全 App 唯一的一份队伍数据。
 * UI 和后台服务读同一个对象，靠【绝对到点时刻】对齐，
 * 不靠谁去同步 tick —— 服务和界面各算各的，结果一致。
 *
 * base 落盘：进程被杀、闹钟把 App 重新唤起时，dueAt 必须还是原来那个，
 * 否则一重启「到点时刻」就往前跳，闹钟白定。
 */
object Teams {

    @Volatile private var initialized = false
    @Volatile private var appCtx: android.content.Context? = null
    var list: List<Team> = emptyList()
        private set

    // 上一帧算出来的到点时刻：连续两帧一致才写（防单帧读错）
    private val pendingDue = HashMap<Int, Long>()

    // 1.0.8b：滑窗猜出来的地名，上一帧认到的远征编号 —— 两帧同编号才写
    private val pendingCode = HashMap<Int, String>()

    // 连续读到「在家」的帧数：待机是常驻状态，但单帧读到空也可能是面板被挡了一下，
    // 连两帧都空才认（12-09 之后加的，为的是「读不到」和「在家」不再混成一件事）
    private val pendingIdle = HashMap<Int, Int>()

    // 1.0.8g：还有等第二帧确认的读数吗？
    // 五队全都有结论、也没有 pending → 盘上的就是刚读到的，不用写盘也算「已确认」。
    // （重新点一次「读取状况」时数据已经在盘上、wrote 永远 false → 1.0.8e 的灯会一直卡在「读取中…」）
    val hasPending: Boolean
        get() = pendingDue.isNotEmpty() || pendingCode.isNotEmpty() || pendingIdle.isNotEmpty()

    // 1.0.14h：每一轮读取开始（onStartCommand）时清一次 —— 上一轮没确认完的 pending
    // 时间基准是上一轮的，跨轮留着只会把新帧否掉（12-27 清空 → 重读实测：4、5 队
    // 靠上一轮残值差 2.9 秒永远过不了确认，盘里一直是 -2）。
    fun beginRound() {
        pendingDue.clear()
        pendingCode.clear()
        pendingIdle.clear()
    }

    fun init(ctx: android.content.Context) {
        if (initialized) return
        appCtx = ctx.applicationContext
        val sp = ctx.applicationContext.getSharedPreferences("yz", android.content.Context.MODE_PRIVATE)
        var base = sp.getLong("base", 0L)
        if (base <= 0L) {
            base = System.currentTimeMillis()
            sp.edit().putLong("base", base).apply()
        }
        val fresh = build(base)
        // 识别写过的到点时刻优先 —— 那才是真的，示例数据只是占位
        val saved = sp.getString("due", "") ?: ""
        val map = fresh.associateBy { it.no }.toMutableMap()
        if (saved.isNotBlank()) {
            for (part in saved.split(";")) {
                val kv = part.split(":")
                if (kv.size < 2) continue
                val no = kv[0].toIntOrNull() ?: continue
                val due = kv[1].toLongOrNull() ?: continue
                val code = if (kv.size >= 3) kv[2] else ""
                val old = map[no] ?: continue
                // 1.0.14a：-2 = 「未安排」（初始空本丸）的记号，直接留 build 里的默认值
                if (due == -2L) continue
                val info = YZ_TABLE[code]
                // due <= 0 是他自己按「这一队在家」存下的（面板读到待机就写 -1）。
                // 重启后不能当成「远征进行中」——那句谎话一挂就是十几分钟。
                map[no] = if (due <= 0L)
                    old.copy(dueAt = -1L, minutes = 0, code = "", chapter = "",
                        place = "在家 · 待机", res = emptyList(), f = 0, exp = 0 to 0)
                else if (info != null)
                    old.copy(
                        dueAt = due, place = info.n, code = info.c, chapter = info.m,
                        minutes = info.d, res = info.res, f = info.f, exp = info.exp
                    )
                else old.copy(
                    dueAt = due, minutes = 0,
                    // 没认出名字就别留空 —— 空字符串会把卡片上那行标题吃掉，
                    // 看起来像「这队没有目的地」。写一句实话，至少不是假的。
                    // 资源也一起清：不知道是哪张图，摆一份别的图的收获就是骗人。
                    place = if (code.isNotBlank()) code else "远征进行中",
                    code = "", chapter = "", res = emptyList(), f = 0, exp = 0 to 0
                )
            }
        }
        list = map.values.sortedBy { it.no }
        initialized = true
    }

    private fun persistDue() {
        val ctx = appCtx ?: return
        val sp = ctx.getSharedPreferences("yz", android.content.Context.MODE_PRIVATE)
        // 1.0.14a：「未安排」和「在家 · 待机」都是 dueAt=-1，原样写盘分不出来 ——
        // 清空后一重启就全变成「在家 · 待机」。未安排单独写 -2 当记号。
        val s = list.joinToString(";") { t ->
            if (t.place == "未安排") "${t.no}:-2:" else "${t.no}:${t.dueAt}:${t.code}"
        }
        sp.edit().putString("due", s).apply()
    }

    /**
     * 把「状况」面板读到的五条写进来。
     *
     * 规则（防误伤）：
     *  - 读到「远征中」且六位数字全读对、结构也合法 → 用它算 dueAt
     *  - **名字认出来了 → 拿单程时长当尺子**：剩余秒数超过这张图的单程，
     *    说明数字读飞了，这一帧直接丢掉。这是他要的「加一层判断，不会乱判」
     *  - 算出 dueAt 之后，要**连续两帧给出同一个到点时刻**才写
     *      （due = now + 剩余秒，这个值跟帧无关，稳定；一帧读错下一帧就对不上，
     *        自然被挡掉 —— 12-09 那次 00:53:00 读成 00:53:10 就是靠这道挡的）
     *  - 读到「远征中」但数字没读全 → 这一次不动，等下一帧
     *  - 读到「待机中」               → 清掉（面板就是真相）
     *  - 与旧的差不到 3 秒且编号没变   → 不写盘，省 IO
     *
     * 名字认出来就把整行数据一次填满（区域、单程、四项资源、小判、加速符、经验）；
     * 只认出区域就先填个区域名，等模板补齐再往上走一级。
     */
    fun applyPanel(rows: List<PanelReader.Row>, now: Long): Boolean {
        if (!initialized) return false
        val map = list.associateBy { it.no }.toMutableMap()
        var changed = false
        for (r in rows) {
            val old = map[r.no] ?: continue
            val sec = r.sec
            val info = r.code?.let { YZ_TABLE[it] }
            if (sec != null) {
                pendingIdle.remove(r.no)
                // 1.0.14f（12-27 回归 1280×720 实测）：屏幕显示 00:00:00 时 due = now + 0 每帧都变 →
                //   两帧确认（差 ≤2s）和快通道（|旧 due − 新 due| < 4s）永远过不了 → pendingDue 一直挂着 →
                //   hasPending=true → 读全灯永远不亮、30 秒超时（读值其实全对）。
                // 1.0.14g（小昼 12-27 定）：00:00:00 就是「到点」的信号 —— 游戏自己到点不提醒
                //   （要在别处切一下回来才显示结束），这个 0 正好拿来交给 MonitorService 响铃。
                //   → 写 dueAt = now（= 已到点·可收），不挂 pending，本轮仍算有结论（clock 非空）。
                //   已经记成到点（old.dueAt <= now）就不重复写盘。
                if (sec == 0) {
                    pendingDue.remove(r.no)
                    pendingCode.remove(r.no)
                    if (!(old.arranged && old.dueAt <= now)) {
                        map[r.no] = if (info != null)
                            old.copy(
                                dueAt = now, place = info.n, code = info.c, chapter = info.m,
                                minutes = info.d, res = info.res, f = info.f, exp = info.exp
                            )
                        else if (old.code.isNotBlank())
                            old.copy(dueAt = now)
                        else old.copy(
                            dueAt = now, minutes = 0, code = "", chapter = "",
                            place = "远征进行中",
                            res = emptyList(), f = 0, exp = 0 to 0
                        )
                        changed = true
                    }
                    continue
                }
                // 1.0.10c（小昼定）：时间可以先写；地名只认「具体地名」（code）才套数据。
                // 只认出大区名（江户/战国的记忆）或没认出 → 不写区域名；旧数据里已有
                // 具体地名的，保留原来那个，不拿区域名盖掉。
                // （1.0.8b 那句「nameGuess 且没编号整行不动」到此为止：那会让时间也写不进来。）
                // 认出了是哪张图：剩余不可能比单程还长（留 60 秒容差），超了就是读错
                if (info != null && sec > info.d * 60 + 60) {
                    pendingDue.remove(r.no)
                    pendingCode.remove(r.no)
                    continue
                }
                val due = now + sec * 1000L
                // 「本地时钟对得上」= 这一帧读出来的到点时刻，跟本地一直在走的倒计时差不到 4 秒。
                // 有它就不必再等第二帧：错的读数会差 10 秒以上（错一位就是 10 秒/1 分钟起），
                // 本地时钟一挡就掉。12-13 晚 MuMu 实测：读不全的帧是偶发的，
                // 死等「连续两帧」会让两队十几秒不更新，明明中间有一帧是全对的。
                // 1.0.8b：滑窗猜出来的数（timeGuess / nameGuess）不许走这条快通道，一律两帧确认。
                val trust = !r.timeGuess && old.arranged && kotlin.math.abs(old.dueAt - due) < 4000L
                // 1.0.10c：只有「猜出来的具体地名」才要两帧同编号；没认出地名（code=null）时不掺和地名。
                val nameCheck = r.nameGuess && r.code != null && r.code != old.code
                if (trust && !nameCheck && old.code == (info?.c ?: "")) {
                    pendingDue.remove(r.no)
                    pendingCode.remove(r.no)
                    continue
                }
                // 两帧一致才认：跟上一帧算出的到点时刻差超 2 秒，就当这帧不可信。
                // 只有「本地时钟对不上」（第一次读到 / 手动改过）才走这条。
                val p = pendingDue[r.no]
                var ok = p != null && kotlin.math.abs(p - due) <= 2000L
                if (ok && nameCheck) ok = pendingCode[r.no] == (r.code ?: "")
                if (!ok) {
                    pendingDue[r.no] = due
                    if (nameCheck) pendingCode[r.no] = r.code ?: "" else pendingCode.remove(r.no)
                    continue
                }
                pendingDue.remove(r.no)
                pendingCode.remove(r.no)
                map[r.no] = if (info != null)
                    old.copy(
                        dueAt = due, place = info.n, code = info.c, chapter = info.m,
                        minutes = info.d, res = info.res, f = info.f, exp = info.exp
                    )
                else if (old.code.isNotBlank())
                    // 这一帧没认出具体地名：时间先更新，地名留原来那个具体的
                    old.copy(dueAt = due)
                else old.copy(
                    // 1.0.10c：没认出具体地名 → 不写「XX的记忆」区域名，地名空着占位，时间先写
                    dueAt = due, minutes = 0, code = "", chapter = "",
                    place = "远征进行中",
                    res = emptyList(), f = 0, exp = 0 to 0
                )
                changed = true
            } else if (!r.running && r.idle) {
                // 名字那一行一个字都没有 → 游戏里这队真的在家。
                // 连两帧都这样才清：单帧读到空可能只是面板被挡了一下、或者截图糊了。
                // 「读到待机中」和「没读到」从此分家 —— 后者什么都不动，倒计时照旧走。
                // ⚠️ 1.0.8f（2026-12-17）：去掉 `old.arranged` 这个前置 ——
                //    清数据/新装/平板首装时库里五队都是「未安排」(arranged=false)，
                //    待机分支永远进不来 → 待机写不进去 → wrote 一直是 false →
                //    1.0.8e 的「已读全」灯（要 committed）也永远亮不了。
                val idleTeam = old.copy(dueAt = -1, minutes = 0, place = "在家 · 待机", code = "", chapter = "",
                    res = emptyList(), f = 0, exp = 0 to 0)
                // 已经是「在家 · 待机」就别每帧都当写盘（不然 committed 之后每帧 wrote=true，白 IO）
                if (old == idleTeam) {
                    pendingIdle.remove(r.no)
                    pendingDue.remove(r.no)
                    pendingCode.remove(r.no)
                    continue
                }
                val n = (pendingIdle[r.no] ?: 0) + 1
                if (n < 2) {
                    pendingIdle[r.no] = n
                    continue
                }
                pendingIdle.remove(r.no)
                pendingDue.remove(r.no)
                pendingCode.remove(r.no)
                map[r.no] = idleTeam
                changed = true
            } else {
                // 既不是远征中、也没确认在家 —— 这一帧没读对，一律不动
                pendingIdle.remove(r.no)
            }
        }
        if (changed) {
            list = map.values.sortedBy { it.no }
            persistDue()
        }
        return changed
    }

    /**
     * 手动校准：只让用户调「时」「分」，秒永远跟着真实时间走。
     *
     * 为什么秒不给调：
     *  - 进游戏、切回来本来就要几秒，为了几秒去拨秒不划算；
     *  - 秒一旦被冻在用户设的那个数上不动，屏幕上那个倒计时就是假的。
     * 所以秒位取【此刻真实的剩余秒】，确认之后它自然接着往下走。
     *
     * 已经到点（过期）的队，秒从 0 起 —— 那种场合不是校准，是重派一队新的。
     */
    /**
     * 用户手动指定「这一队在哪条远征」。
     *
     * 为什么需要这个：名字是逐条攒模板的（一条远征一张名字行图），
     * 没攒到的那条只能显示成「第 X 记忆」或者「远征进行中」，资源表也是空的。
     * 让他自己点一次，三件事一起发生：
     *
     *   1. 地名 / 区域 / 单程 / 四项资源 / 小判 / 加速符 / 经验 立刻填满
     *   2. 那一行的图被存成模板（PanelReader.saveNameTpl），下次自己就认得出
     *   3. 字库从此自己长 —— 不用他刻意派五队、不用截图发我、不用等我打包
     *
     * 到点时刻：已经安排过的保留原值（他只改「去哪」，不改剩余时间）；
     * 没安排的按 now + 单程起算。
     */
    fun assignYz(no: Int, code: String, now: Long): Boolean {
        if (!initialized) return false
        val yz = YZ_TABLE[code] ?: return false
        val map = list.associateBy { it.no }.toMutableMap()
        val old = map[no] ?: return false
        val due = if (old.dueAt > now) old.dueAt else now + yz.d * 60_000L
        map[no] = old.copy(
            place = yz.n, code = yz.c, chapter = yz.m, minutes = yz.d,
            dueAt = due, res = yz.res, f = yz.f, exp = yz.exp
        )
        list = map.values.sortedBy { it.no }
        persistDue()
        return true
    }

    fun adjust(no: Int, hour: Int, min: Int, now: Long): Boolean {
        if (!initialized) return false
        val map = list.associateBy { it.no }.toMutableMap()
        val old = map[no] ?: return false
        val sec = if (old.dueAt > now) (((old.dueAt - now) / 1000L) % 60L).toInt() else 0
        val due = now + (hour.toLong() * 3600L + min.toLong() * 60L + sec) * 1000L
        map[no] = old.copy(dueAt = due)
        list = map.values.sortedBy { it.no }
        persistDue()
        return true
    }

    /**
     * 1.0.12a（小昼定）：对着截图的「校准」——填的是截图上那一帧的剩余时间（HH:MM:SS）。
     *
     * 到点时刻 = 截图拍下的那一刻 + 截图上显示的剩余时间（不是填表那一刻起算，
     * 不然中间隔几十秒就差了）。shotAt <= 0（没有截图）才退回用现在。
     * code 非空就连地名/资源/经验一起套上（20 条列表点选）；空就只改时间，原地名不动。
     */
    fun calibrateTeam(no: Int, hour: Int, min: Int, sec: Int, shotAt: Long, code: String?): Boolean {
        if (!initialized) return false
        if (hour !in 0..23 || min !in 0..59 || sec !in 0..59) return false
        val map = list.associateBy { it.no }.toMutableMap()
        val old = map[no] ?: return false
        val from = if (shotAt > 0) shotAt else System.currentTimeMillis()
        val due = from + (hour.toLong() * 3600L + min.toLong() * 60L + sec.toLong()) * 1000L
        pendingDue.remove(no)
        pendingCode.remove(no)
        pendingIdle.remove(no)
        val yz = code?.let { YZ_TABLE[it] }
        map[no] = if (yz != null)
            old.copy(
                dueAt = due, place = yz.n, code = yz.c, chapter = yz.m,
                minutes = yz.d, res = yz.res, f = yz.f, exp = yz.exp
            )
        else if (old.code.isNotBlank())
            // 没点地名：地名、资源留原来那个具体的
            old.copy(dueAt = due)
        else old.copy(
            // 1.0.12f：原来从「在家 · 待机」改成有时间的远征时，place 还挂着「在家 · 待机」
            // （calibrateTeam 只改 dueAt）—— 清成「远征进行中」，跟面板读到的没认出地名同一口径
            dueAt = due, minutes = 0, code = "", chapter = "",
            place = "远征进行中", res = emptyList(), f = 0, exp = 0 to 0
        )
        list = map.values.sortedBy { it.no }
        persistDue()
        return true
    }

    /**
     * 1.0.12f（12-21 玩家报的 bug）：校准页把这一队存成「在家待机」。
     *
     * 原来校准只有「时/分/秒 ＋ 地名」——待机那队没有时间可填，只能填 00:00:00，
     * 存完 dueAt = 截图那一刻，被当成「已到点 · 可收」，整条是假数据还一直响。
     * 待机就写成跟面板读到待机时同一份：dueAt = -1（arranged=false）＋ place「在家 · 待机」。
     */
    fun setIdleTeam(no: Int): Boolean {
        if (!initialized) return false
        val map = list.associateBy { it.no }.toMutableMap()
        val old = map[no] ?: return false
        pendingDue.remove(no)
        pendingCode.remove(no)
        pendingIdle.remove(no)
        map[no] = old.copy(
            dueAt = -1L, minutes = 0, place = "在家 · 待机", code = "", chapter = "",
            res = emptyList(), f = 0, exp = 0 to 0
        )
        list = map.values.sortedBy { it.no }
        persistDue()
        return true
    }

    /** 这一队结果里目前是否已「有结论」：待机，或者具体地名（code）已在 —— 多帧互补用 */
    fun concluded(no: Int): Boolean {
        val t = list.firstOrNull { it.no == no } ?: return false
        return if (t.arranged) t.code.isNotBlank() else t.place == "在家 · 待机"
    }

    /** 五队里已经有结论的队数（多帧互补：以前读出过、这帧没读出也算） */
    fun concludedCount(): Int = (1..5).count { concluded(it) }

    /**
     * 1.0.11a（12-19 玩家要的）：清除这一队 —— 变回「未安排」，让它能重新读一遍。
     *
     * 为什么需要：状态页偶尔读错一队（或者玩家自己记错了），原来没有任何入口能把这队删掉重来，
     * 只能去把自己的数据清一遍。清除只是把这一队恢复成新装时的样子；
     * 「读全」判定里的 pending 也一起清掉，省得旧读数残留干扰下一轮。
     */
    fun clearTeam(no: Int): Boolean {
        if (!initialized) return false
        val map = list.associateBy { it.no }.toMutableMap()
        map[no] ?: return false
        pendingDue.remove(no)
        pendingCode.remove(no)
        pendingIdle.remove(no)
        map[no] = Team(no, "未安排", "", "", 0, -1L, emptyList(), 0, 0 to 0)
        list = map.values.sortedBy { it.no }
        persistDue()
        return true
    }

    /**
     * 1.0.14a（12-26 玩家要的）：一键清空计时器 —— 五队全回到刚装时的「未安排」。
     * 只清这里：天守阁读数不受影响。清掉就是为了重读，监控照旧不用停；
     * 清完闹钟/通知一起撤，免得旧闹钟在清空后还响。
     */
    fun clearAll(): Boolean {
        if (!initialized) return false
        pendingDue.clear()
        pendingCode.clear()
        pendingIdle.clear()
        list = (1..5).map { Team(it, "未安排", "", "", 0, -1L, emptyList(), 0, 0 to 0) }
        persistDue()
        appCtx?.let { Alarms.rebuild(it) }
        return true
    }

    // 首次打开（清数据 / 新装）就是五队全待机。
    // 12-12 实测：清完数据一打开，主页是「已结束·可收」的假数据 ——
    // 那是 12-07 为测提醒写死的示例，绝不能带进内测版：玩家第一眼就会以为这工具在骗他。
    private fun build(@Suppress("UNUSED_PARAMETER") base: Long): List<Team> =
        (1..5).map { Team(it, "未安排", "", "", 0, -1L, emptyList(), 0, 0 to 0) }
}

fun remainOf(t: Team, now: Long): Int =
    if (!t.arranged) -1 else ((t.dueAt - now) / 1000L).toInt().coerceAtLeast(0)

fun fmtClock(sec: Int): String {
    val s = sec.coerceAtLeast(0)
    return "%02d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
}

fun etaOf(dueAt: Long): String =
    LocalTime.now().plusSeconds(((dueAt - System.currentTimeMillis()) / 1000L).coerceAtLeast(0))
        .format(DateTimeFormatter.ofPattern("HH:mm"))

// 进度 = 已走 / 全程。分母必须是任务总时长 minutes×60，
// 不能拿「刚派出去时的剩余」当分母，那样刚派出去进度就接近 0。
fun progressOf(t: Team, now: Long): Float {
    val total = t.minutes * 60_000f
    if (!t.arranged || total <= 0f) return 0f
    val remain = (t.dueAt - now).coerceAtLeast(0L)
    return (1f - remain / total).coerceIn(0f, 1f)
}

fun teamName(no: Int): String = "第${"一二三四五".getOrNull(no - 1) ?: no}部队"

/**
 * 内部编号 → 游戏里给人看的「几-几」：A→一…E→五，1→一…4→四。
 * 例：D4 → 四-四（比叡山延历寺）。它不靠读画面，是认出行名后查表得来的。
 */
fun yzSerial(c: String): String {
    if (c.length < 2) return c
    val a = "ABCDE".indexOf(c[0])
    val b = c[1] - '1'
    if (a !in 0..4 || b !in 0..3) return c
    val cn = "一二三四五"
    return "${cn[a]}-${cn[b]}"
}

/**
 * 20 条远征的全表 —— 原样取自
 *   D:\鸣\小昼与墨-墨迹\游戏攻略\远征查询小工具\data.js
 * 他自己那份数据，一条没改。
 *
 * c 编号｜n 远征名｜m 区域｜d 单程分钟
 * res 四项资源（大成功满额，成功值 = ÷1.5 取整）｜k 小判｜f 加速符｜exp 审神者经验（成功,大成功）
 *
 * 这张表是「认出名字之后」要用的那份数据：行名 → 编号 → 这里把区域、时长、
 * 资源、小判、加速符、经验一次全填上。没有它，详情页只剩一个倒计时。
 */
data class Yz(
    val c: String,
    val n: String,
    val m: String,
    val d: Int,
    val res: List<Res>,
    val k: Int,
    val f: Int,
    val exp: Pair<Int, Int>,
)

val YZ_TABLE: Map<String, Yz> = listOf(
    Yz("A1", "鸟羽·伏见之战", "维新的记忆", 10, listOf(Res("木炭", 15), Res("玉钢", 22)), 0, 0, 10 to 25),
    Yz("A2", "改革派暴乱", "维新的记忆", 30, listOf(Res("冷却材", 45), Res("砥石", 45)), 0, 0, 20 to 70),
    Yz("A3", "甲州胜沼之战", "维新的记忆", 20, listOf(Res("木炭", 30), Res("冷却材", 30)), 0, 0, 20 to 65),
    Yz("A4", "白河战线", "维新的记忆", 60, listOf(Res("玉钢", 90), Res("砥石", 90)), 0, 0, 35 to 135),
    Yz("B1", "公武合体运动", "江户的记忆", 90, listOf(Res("冷却材", 135), Res("砥石", 135)), 200, 0, 55 to 285),
    Yz("B2", "加役方人足寄场", "江户的记忆", 180, listOf(Res("玉钢", 75), Res("砥石", 375)), 200, 0, 100 to 570),
    Yz("B3", "享保大饥荒", "江户的记忆", 120, listOf(Res("木炭", 180), Res("冷却材", 180)), 0, 1, 70 to 380),
    Yz("B4", "天下泰平", "江户的记忆", 150, listOf(Res("玉钢", 270), Res("砥石", 180)), 0, 0, 90 to 585),
    Yz("C1", "美浓国决战", "织丰的记忆", 240, listOf(Res("木炭", 195), Res("玉钢", 360)), 0, 1, 130 to 760),
    Yz("C2", "举起反旗的原因", "织丰的记忆", 180, listOf(Res("玉钢", 150), Res("冷却材", 90), Res("砥石", 225)), 0, 0, 105 to 700),
    Yz("C3", "安土城的警备", "织丰的记忆", 600, listOf(Res("木炭", 300), Res("冷却材", 750)), 400, 0, 315 to 2325),
    Yz("C4", "天下布武", "织丰的记忆", 480, listOf(Res("玉钢", 300), Res("砥石", 750)), 0, 0, 255 to 1860),
    Yz("D1", "长篠城攻城战", "战国的记忆", 120, listOf(Res("玉钢", 120), Res("冷却材", 150), Res("砥石", 90)), 0, 1, 80 to 540),
    Yz("D2", "西上作战", "战国的记忆", 300, listOf(Res("木炭", 150), Res("玉钢", 570)), 400, 0, 170 to 1345),
    Yz("D3", "甲相骏三国同盟", "战国的记忆", 720, listOf(Res("木炭", 150), Res("玉钢", 300), Res("冷却材", 750)), 0, 0, 385 to 3600),
    Yz("D4", "比叡山延历寺", "战国的记忆", 360, listOf(Res("木炭", 225), Res("砥石", 600)), 700, 0, 200 to 1610),
    Yz("E1", "镰仓防卫战", "武家的记忆", 720, listOf(Res("木炭", 375), Res("玉钢", 375), Res("冷却材", 375)), 0, 0, 380 to 3220),
    Yz("E2", "元寇防垒", "武家的记忆", 1080, listOf(Res("木炭", 300), Res("玉钢", 750), Res("冷却材", 450)), 700, 0, 560 to 4830),
    Yz("E3", "备齐流镝马", "武家的记忆", 900, listOf(Res("木炭", 525), Res("玉钢", 300), Res("冷却材", 150), Res("砥石", 375)), 700, 0, 475 to 4500),
    Yz("E4", "奥州合战", "武家的记忆", 1440, listOf(Res("木炭", 450), Res("玉钢", 600), Res("冷却材", 750)), 700, 3, 745 to 7200),
).associateBy { it.c }
