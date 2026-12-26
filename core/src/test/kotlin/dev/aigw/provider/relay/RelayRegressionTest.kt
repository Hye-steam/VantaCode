package dev.aigw.provider.relay

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.gateway.Engine
import dev.aigw.pool.AccountPool
import dev.aigw.provider.*
import dev.aigw.provider.jimeng.JimengCredits
import dev.aigw.provider.jimeng.JimengProvider
import dev.aigw.provider.raccoon.RaccoonPoints
import dev.aigw.provider.raccoon.RaccoonProtocol
import dev.aigw.util.Http
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.LocalDate

class RelayRegressionTest {
    @get:Rule val folder = TemporaryFolder()

    private fun obj(text: String) = JsonParser.parseString(text).asJsonObject
    private fun turns(n: Int) = JsonArray().apply {
        add(obj("""{"role":"developer","content":"policy"}"""))
        repeat(n) { add(obj("""{"role":"assistant","content":"$it"}""")) }
        add(obj("""{"role":"user","content":"current"}"""))
    }

    @Test fun providerRoutesRespectSwitchAndCooldown() {
        val engine = Engine(folder.root)
        for (id in listOf("mengma", "dshapi", "openminds", "jarvis", "xingchi", "keyruo")) {
            val account = ProviderAccount(id, "one", id, apiKey = "fake")
            val state = AccountState()
            engine.pool.add(account, state)
            val model = "$id/vendor/name"
            assertEquals("vendor/name", engine.resolveCandidates(model).single().actualModel)
            engine.settings.disabledProviders.add(id)
            assertTrue(engine.resolveCandidates(model).isEmpty())
            engine.settings.disabledProviders.remove(id)
            engine.pool.get(id, "one")!!.state.cooldownUntil = Long.MAX_VALUE
            assertTrue(engine.resolveCandidates(model).isEmpty())
        }
        assertEquals(404, engine.generateMengMaImages(obj("""{"model":"mengma/gpt-image-2"}""")).status)
    }

    @Test fun onlyOlderHistoryIsArchived() {
        val short = turns(99)
        assertSame(short, ResponsesWire.packInput(short, 100))
        val input = turns(100)
        input[1].asJsonObject.add("content", JsonParser.parseString("""[{"type":"input_image","image_url":"data:image/png;base64,AAAA"}]"""))
        val packed = ResponsesWire.packInput(input, 100)
        assertEquals(85, ResponsesWire.countModelTurns(packed))
        assertEquals(input[0], packed[0])
        val parts = packed[1].asJsonObject.getAsJsonArray("content")
        val archive = parts[1].asJsonObject["text"].asString
        assertFalse(archive.contains("policy"))
        assertTrue(archive.contains("archived_attachment"))
        assertFalse(archive.contains("base64"))
        assertEquals(input[1].asJsonObject.getAsJsonArray("content")[0], parts[3])
        assertEquals(input.last(), packed.last())
        assertEquals(100, ResponsesWire.countModelTurns(input))
    }

    @Test fun noSplitOrReplayOfTools() {
        val input = turns(100)
        input.set(15, obj("""{"type":"function_call","call_id":"x"}"""))
        assertTrue(ResponsesWire.packInput(input, 100).contains(input[15]))
        input.asList().add(19, obj("""{"type":"function_call_output","call_id":"x"}"""))
        val packed = ResponsesWire.packInput(input, 100)
        assertTrue(packed.contains(input[15]))
        assertTrue(packed.contains(input[19]))
        val small = ResponsesWire.packInput(input, 3)
        assertFalse(small.contains(input[15]))
        assertFalse(small.contains(input[19]))
        val archived = small[1].asJsonObject.getAsJsonArray("content")[1].asJsonObject["text"].asString
        val records = JsonParser.parseString(archived).asJsonArray
        assertTrue(records.contains(input[15]) && records.contains(input[19]))
        input.remove(19)
        assertSame(input, ResponsesWire.packInput(input, 3))
    }

    @Test fun retryOnceThenReuseBudgetForExactScope() {
        val file = folder.root.resolve("limits.json")
        val error = Http.Result(400, """{"error":{"code":"session_turn_limit_exceeded","message":"上限 15 轮"}}""")
        fun requests(model: String, result: Http.Result): List<Int> {
            val body = JsonObject().apply { add("input", turns(21)) }
            val sent = mutableListOf<Int>()
            TurnBudgets(file).request("dummy-private", model, body) {
                sent.add(ResponsesWire.countModelTurns(body.getAsJsonArray("input")))
                result
            }
            return sent
        }
        val first = requests("a", error)
        assertEquals(2, first.size)
        assertTrue(first.last() < 10)
        assertFalse(file.readText().contains("dummy-private"))
        assertEquals(listOf(first.last()), requests("a", Http.Result(200, "")))
        assertEquals(listOf(21), requests("b", Http.Result(400, "{}")))
        assertNull(ResponsesWire.turnBudget("{}", 50))
    }

    @Test fun completedAndJsonCarryTheSameToolUsage() {
        val full = """{"id":"r1","created_at":12,"output":[{"type":"function_call","call_id":"x","name":"read","arguments":"{}"}],"usage":{"input_tokens":20,"output_tokens":3,"input_tokens_details":{"cached_tokens":8}}}"""
        for (wire in listOf(full, "data: {\"type\":\"response.completed\",\"response\":$full}\n\ndata: [DONE]")) {
            val result = ResponsesWire.parseSse(wire)
            assertEquals("x", result.toolCalls.single().callId)
            assertEquals(8, result.usage.cached)
            assertEquals("r1", result.responseId)
            assertEquals(2, ResponsesWire.toChunkFrames(result, "a").size)
        }
    }

    @Test fun modelFallbackAndImageText() {
        val provider = MengMaProvider()
        assertEquals(7, MengMaProvider.DEFAULT_MODELS.size)
        assertEquals(listOf("a", "b"), relayModels(emptyList()) { Http.Result(200, """["a",{"id":"b"},null]""") })
        assertEquals(listOf("a"), relayModels(listOf("a")) { error("offline") })
        val body = obj("""{"data":[{"url":"https://example.invalid/p"},{"b64_json":"AAAA"}],"usage":{"cost":1,"duration_ms":1789}}""")
        val text = provider.markdown(body, "gpt-image-2")!!
        assertTrue(text.contains("data:image/png;base64,AAAA"))
        assertTrue(text.contains("CNY"))
        assertTrue(text.contains("2 秒"))
        val request = obj("""{"messages":[{"role":"system","content":"conversation title"},{"role":"user","content":[{"type":"text","text":"标题"}]},{"role":"assistant","content":"ignore"}]}""")
        val result = provider.chat(ProviderAccount("mengma", "one", "m"), ChatRequest("gpt-image-2", request, false), null)
        assertTrue((result as ChatResult.Aggregated).json.toString().contains("标题"))
    }

    @Test fun siteCheckinHonorsServerState() {
        val p = MengMaProvider()
        fun ok(body: String) = Http.Result(200, body)
        assertSame(CheckinResult.Skipped, p.checkinSite(ok("""{"enabled":false}""")) { error("posted") })
        assertTrue(p.checkinSite(ok("""{"checked_today":true}""")) { error("posted") } is CheckinResult.Done)
        assertTrue(p.checkinSite(ok("{}")) { Http.Result(409, "") } is CheckinResult.Done)
        val gained = p.checkinSite(ok("{}")) { ok("""{"reward":12}""") } as CheckinResult.Done
        assertTrue(gained.message.contains("¥12"))
        assertThrows(IllegalStateException::class.java) { p.checkinSite(Http.Result(403, "")) { fail(); ok("{}") } }
        assertTrue(p.balance(p.importCredentials("dummy-key")).isFailure)
    }

    @Test fun accountUpgradeDoesNotRelabelDollars() {
        val a = MengMaProvider().importCredentials("dummy-key")
        AccountPool(folder.root).add(a, AccountState(balance = 12.0, balanceUnit = "USD"))
        val pool = AccountPool(folder.root)
        assertNull(pool.all().single().state.balance)
        pool.updateBalance(a.providerId, a.uid, BalanceInfo(0.0, unit = "CNY"))
        assertEquals("CNY", AccountPool(folder.root).all().single().state.balanceUnit)
        assertEquals(0.0, pool.all().single().state.balance!!, 0.0)
    }

    @Test fun jimengUsesReceiptAndVipBalance() {
        var claims = 0
        val p = JimengCredits { path, _ ->
            if (path.endsWith("credit_receive")) {
                claims++
                Http.Result(200, """{"ret":0,"data":{"response":"{\"receive_quota\":66}"}}""")
            } else Http.Result(200, """{"data":{"credit":{"gift_credit":1,"vip_credit":8}}}""")
        }
        assertEquals(9.0, p.total()!!, 0.0)
        assertTrue(p.checkin().message.contains("66"))
        assertEquals(1, claims)
        assertEquals(1024, JimengProvider().pickSize("high_aes_general_v20_L").second)
    }

    @Test fun pendingClaimIsNotSuccessAndDaysUseBeijing() {
        val today = LocalDate.of(2026,12,27)
        val bills = JsonParser.parseString("""[{"points":7,"created_at":"2026-12-26T16:00:00Z","biz_type":"daily_grant"},{"points":2,"created_at":"2026-12-26T15:59:00Z"}]""").asJsonArray
        assertEquals(7L, RaccoonProtocol.grantedPoints(bills, today))
        val fake = RaccoonPoints { path ->
            if (path.contains("bills")) Http.Result(200, """{"data":{"items":[]}}""")
            else Http.Result(200, """{"data":{"daily_point_claim":{"enabled":true,"status":"claimable"}}}""")
        }
        assertTrue(fake.checkin(today).isFailure)
        val last = Instant.parse("2026-12-26T15:59:59Z").toEpochMilli()
        assertFalse(AccountState(lastCheckinAt = last).checkedInToday(last + 1000))
    }
}
