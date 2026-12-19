package build.raft.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The `runtime_stop_hung` owner notice (botiverse/slock#19363, `systemNotice.agentStopHung.*`): a
 * generic system notice whose eight-locale text is copied verbatim from the slock catalog
 * (`packages/shared/src/systemNoticeMessages.ts`). The App reads and renders it with no catalog of its own.
 */
class StopHungSystemNoticeTest {
    private val agentId = "0f1e2d3c-4b5a-4968-8776-5a4b3c2d1e0f"
    private val agentRef = ActionCardSpecEntityRef(ActionCardSpecEntityKind.Agent, agentId, null, "Cody")

    private val catalog: Map<String, Map<String, String>> =
        mapOf(
            "stuck" to
                mapOf(
                    "en" to "{agent} is stuck: its runtime on the computer {computer} was told to stop {duration} ago and never finished stopping. Messages and reminders to it wait until this is cleared.",
                    "es" to "{agent} está atascado: se le pidió a su runtime en la computadora {computer} que se detuviera hace {duration} y nunca terminó de detenerse. Los mensajes y recordatorios para él esperan hasta que esto se resuelva.",
                    "pt-br" to "{agent} está travado: o runtime dele no computador {computer} recebeu a ordem de parar há {duration} e nunca terminou de parar. Mensagens e lembretes para ele ficam esperando até que isso seja resolvido.",
                    "ru" to "{agent} завис: его среде выполнения на компьютере {computer} {duration} назад велели остановиться, но она так и не остановилась. Сообщения и напоминания для него ждут, пока это не будет исправлено.",
                    "ko" to "{agent}이(가) 멈춰 있어요: 컴퓨터 {computer}의 런타임이 {duration} 전에 중지 요청을 받았지만 아직 중지되지 않았어요. 해결될 때까지 이 에이전트에게 보낸 메시지와 리마인더는 대기해요.",
                    "ja" to "{agent} が止まったままです：コンピューター {computer} 上のランタイムは {duration} 前に停止を指示されましたが、まだ停止していません。解消されるまで、このエージェントへのメッセージとリマインダーは待機したままです。",
                    "zh-cn" to "{agent} 卡住了：它在电脑 {computer} 上的运行时 {duration} 前收到停止指令，但一直没有停下来。发给它的消息和提醒会一直等着，直到这个问题解决。",
                    "zh-tw" to "{agent} 卡住了：它在電腦 {computer} 上的執行環境 {duration} 前收到停止指令，但一直沒有停下來。傳給它的訊息和提醒會一直等著，直到這個問題解決。",
                ),
            "fix" to
                mapOf(
                    "en" to "To fix it, open {agent}'s page and choose Stop, then Start. Its waiting messages are delivered once it starts.",
                    "es" to "Para solucionarlo, abre la página de {agent} y elige Detener y luego Iniciar. Sus mensajes en espera se entregan en cuanto se inicie.",
                    "pt-br" to "Para resolver, abra a página de {agent} e escolha Parar e depois Iniciar. As mensagens em espera são entregues assim que ele iniciar.",
                    "ru" to "Чтобы исправить, откройте страницу {agent} и нажмите «Остановить», затем «Запустить». Ожидающие сообщения будут доставлены после запуска.",
                    "ko" to "해결하려면 {agent}의 페이지를 열고 \"중지\"를 누른 다음 \"시작\"을 누르세요. 시작되면 대기 중인 메시지가 전달돼요.",
                    "ja" to "解決するには、{agent} のページを開き、「停止」を選んでから「起動」を選んでください。起動すると、待機中のメッセージが届きます。",
                    "zh-cn" to "解决办法：打开 {agent} 的页面，先点“停止”，再点“启动”。启动后，等着的消息会送达。",
                    "zh-tw" to "解決辦法：打開 {agent} 的頁面，先點「停止」，再點「啟動」。啟動後，等著的訊息會送達。",
                ),
            "fixedIn" to
                mapOf(
                    "en" to "Raft Computer {version} fixes this. Update the computer when the update is offered.",
                    "es" to "Raft Computer {version} soluciona esto. Actualiza la computadora cuando se ofrezca la actualización.",
                    "pt-br" to "O Raft Computer {version} corrige isso. Atualize o computador quando a atualização for oferecida.",
                    "ru" to "Raft Computer {version} исправляет это. Обновите компьютер, когда будет предложено обновление.",
                    "ko" to "Raft Computer {version}에서 이 문제가 해결됐어요. 업데이트가 제공되면 컴퓨터를 업데이트하세요.",
                    "ja" to "Raft Computer {version} でこの問題は修正されています。アップデートが表示されたら、このコンピューターを更新してください。",
                    "zh-cn" to "Raft Computer {version} 修复了这个问题，有更新时请升级这台电脑。",
                    "zh-tw" to "Raft Computer {version} 修正了這個問題，有更新時請升級這台電腦。",
                ),
            "autoRestartFailed" to
                mapOf(
                    "en" to "Raft tried restarting it once and it is still stuck.",
                    "es" to "Raft intentó reiniciarlo una vez y sigue atascado.",
                    "pt-br" to "O Raft tentou reiniciá-lo uma vez e ele continua travado.",
                    "ru" to "Raft один раз попытался перезапустить его, но он всё ещё завис.",
                    "ko" to "Raft가 한 번 다시 시작해 봤지만 여전히 멈춰 있어요.",
                    "ja" to "Raft が一度再起動を試みましたが、まだ止まったままです。",
                    "zh-cn" to "Raft 已经尝试重启过它一次，但它还是卡住了。",
                    "zh-tw" to "Raft 已經嘗試重新啟動過它一次，但它還是卡住了。",
                ),
            "workersStopped" to
                mapOf(
                    "en" to "Its Workers were stopped too.",
                    "es" to "Sus Workers también se detuvieron.",
                    "pt-br" to "Os Workers dele também foram parados.",
                    "ru" to "Его Workers тоже были остановлены.",
                    "ko" to "이 에이전트의 Worker도 함께 중지됐어요.",
                    "ja" to "このエージェントの Worker も停止しました。",
                    "zh-cn" to "它的 Worker 也一起停止了。",
                    "zh-tw" to "它的 Worker 也一起停止了。",
                ),
            "agentPage" to
                mapOf(
                    "en" to "Agent page: {url}",
                    "es" to "Página del agente: {url}",
                    "pt-br" to "Página do agente: {url}",
                    "ru" to "Страница агента: {url}",
                    "ko" to "에이전트 페이지: {url}",
                    "ja" to "エージェントページ：{url}",
                    "zh-cn" to "Agent 页面：{url}",
                    "zh-tw" to "Agent 頁面：{url}",
                ),
        )

    private fun line(key: String, params: String? = null): String {
        val text = JsonObject(catalog.getValue(key).mapValues { JsonPrimitive(it.value) })
        return """{"key":"systemNotice.agentStopHung.$key","text":$text${if (params != null) ""","params":$params""" else ""}}"""
    }

    private val agentParam = """{"kind":"agent","id":"$agentId","fallback":"Cody"}"""

    private fun notice(
        autoRestart: Boolean = false,
        workers: Boolean = false,
        fixVersion: String? = null,
        page: Boolean = true,
    ): SystemNotice {
        val lines =
            buildList {
                add(line("stuck", """{"agent":$agentParam,"computer":"Studio Mac","duration":{"type":"duration","ms":1260000}}"""))
                if (autoRestart) add(line("autoRestartFailed"))
                if (workers) add(line("workersStopped"))
                add(line("fix", """{"agent":$agentParam}"""))
                if (fixVersion != null) add(line("fixedIn", """{"version":"$fixVersion"}"""))
                if (page) add(line("agentPage", """{"url":"https://app.example/s/acme/agent/$agentId"}"""))
            }
        val metadata = Json.parseToJsonElement("""{"kind":"system-notice","version":1,"lines":[${lines.joinToString(",")}]}""")
        return assertNotNull(readSystemNotice(metadata))
    }

    private fun SystemNotice.render(locale: String): List<List<SystemNoticeSegment>> = lines.map { renderSystemNoticeLine(it, locale) }

    @Test
    fun everyLocaleReadsAndRendersTheCatalogLine() {
        val notice = notice(fixVersion = "1.73.0")
        for (locale in ACTION_CARD_SPEC_LOCALES) {
            for (line in notice.lines) {
                assertEquals(catalog.getValue(line.key.substringAfterLast('.')).getValue(locale), line.text[locale], "${line.key} $locale")
            }
            val rendered = notice.render(locale)
            assertEquals(4, rendered.size)
            // stuck: agent entity, computer name, duration; fix: agent; fixedIn: the version; page: the address.
            assertEquals(SystemNoticeSegment.Ref(agentRef), rendered[0].filterIsInstance<SystemNoticeSegment.Ref>().single())
            assertEquals(SystemNoticeSegment.Duration(1_260_000), rendered[0].filterIsInstance<SystemNoticeSegment.Duration>().single())
            assertEquals(true, rendered[0].filterIsInstance<SystemNoticeSegment.Text>().any { "Studio Mac" in it.text }, locale)
            assertEquals(true, rendered[2].filterIsInstance<SystemNoticeSegment.Text>().any { "1.73.0" in it.text }, locale)
            assertEquals(true, rendered[3].filterIsInstance<SystemNoticeSegment.Text>().any { "https://app.example/s/acme/agent/$agentId" in it.text }, locale)
        }
    }

    @Test
    fun conditionalLinesAreOnlyThoseTheServerSent() {
        assertEquals(
            listOf("stuck", "fix", "agentPage").map { "systemNotice.agentStopHung.$it" },
            notice().lines.map { it.key },
        )
        assertEquals(
            listOf("stuck", "autoRestartFailed", "workersStopped", "fix", "fixedIn", "agentPage").map { "systemNotice.agentStopHung.$it" },
            notice(autoRestart = true, workers = true, fixVersion = "1.73.0").lines.map { it.key },
        )
    }

    @Test
    fun theAgentPageLineOpensTheAgent() {
        assertEquals(agentRef, notice().stopHungAgentPage())
        assertNull(notice(page = false).stopHungAgentPage())
    }

    @Test
    fun otherNoticesHaveNoAgentPage() {
        val other =
            Json.parseToJsonElement(
                """{"kind":"system-notice","version":1,"lines":[{"key":"systemNotice.channel.archivedBy","text":{"en":"{agent} archived this channel"},"params":{"agent":$agentParam}}]}""",
            )
        assertNull(assertNotNull(readSystemNotice(other)).stopHungAgentPage())
    }
}
