package me.lampu.lampcord

import me.lampu.lampcord.shared.clash.ClashSubscriptionParser
import me.lampu.lampcord.shared.clash.buildMihomoConfigYaml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClashSubscriptionParserTest {

    @Test
    fun generatesSelfContainedLocalOnlyMihomoConfig() {
        val yaml = buildMihomoConfigYaml(mixedPort = 17890, controllerPort = 19090, secret = "abc123")
        assertTrue(yaml.contains("mixed-port: 17890"))
        assertTrue(yaml.contains("bind-address: 127.0.0.1"))
        assertTrue(yaml.contains("external-controller: 127.0.0.1:19090"))
        assertTrue(yaml.contains("secret: \"abc123\""))
        assertTrue(yaml.contains("find-process-mode: off"))
        assertTrue(yaml.contains("global-client-fingerprint: chrome"))
        assertTrue(yaml.contains("geodata-mode: false"))
        assertTrue(yaml.contains("geo-auto-update: false"))
        assertFalse(yaml.contains("\n  fallback:"))
        assertTrue(yaml.contains("enable: true"))
        assertTrue(yaml.contains("default-nameserver:"))
        assertTrue(yaml.contains("proxy-server-nameserver:"))
        assertTrue(yaml.contains("type: url-test"))
        assertTrue(yaml.contains("path: ./providers/sub.yaml"))
        assertFalse(yaml.contains("skip-cert-verify: true"))
        assertTrue(yaml.contains("- MATCH,QQCord"))

        val skipCertYaml = buildMihomoConfigYaml(
            mixedPort = 17890,
            controllerPort = 19090,
            secret = "abc123",
            skipCertVerify = true
        )
        assertTrue(skipCertYaml.contains("skip-cert-verify: true"))
    }

    @Test
    fun parsesGroupDelayMapAndErrorMessages() {
        val map = ClashSubscriptionParser.parseGroupDelayResponse("""{"香港 01": 85, "日本 02": 132, "无效": 0}""")
        assertEquals(2, map.size)
        assertEquals(85, map["香港 01"])
        assertEquals(132, map["日本 02"])
        assertEquals("proxy timeout", ClashSubscriptionParser.extractErrorMessage("""{"message":"proxy timeout"}"""))
    }

    @Test
    fun parsesSubscriptionUserinfoHeader() {
        val header = "upload=1073741824; download=2147483648; total=107374182400; expire=1798761600"
        val summary = ClashSubscriptionParser.parseSubscriptionUserinfo(header)
        assertTrue(summary.contains("已用 3.0GB / 100.0GB"))
        assertTrue(summary.contains("到期 2027-01-01") || summary.contains("到期 2026-12-31"))
        assertEquals("", ClashSubscriptionParser.parseSubscriptionUserinfo(null))
    }

    @Test
    fun parsesProxiesAndDelaysFromMihomoControllerJson() {
        val json = """
            {
              "proxies": {
                "QQCord": {
                  "type": "Selector",
                  "now": "香港 01",
                  "all": ["香港 01", "日本 02", "DIRECT"]
                },
                "香港 01": {
                  "type": "VLESS",
                  "history": [{"time": "2026-12-25T00:00:00Z", "delay": 68}]
                },
                "日本 02": {
                  "type": "Hysteria2",
                  "history": []
                },
                "DIRECT": {
                  "type": "Direct"
                }
              }
            }
        """.trimIndent()

        val (selected, nodes) = ClashSubscriptionParser.parseProxiesResponse(json, "QQCord")
        assertEquals("香港 01", selected)
        assertEquals(2, nodes.size)
        assertEquals("VLESS", nodes[0].type)
        assertEquals(68, nodes[0].delayMs)
        assertEquals("日本 02", nodes[1].name)
        assertEquals("Hysteria2", nodes[1].type)
        assertNull(nodes[1].delayMs)

        assertEquals(142, ClashSubscriptionParser.parseDelayResponse("""{"delay":142}"""))
        assertNull(ClashSubscriptionParser.parseDelayResponse("""{"message":"timeout"}"""))
    }

    @Test
    fun detectsHtmlErrorPages() {
        assertTrue(ClashSubscriptionParser.isLikelyHtmlErrorPage("<!DOCTYPE html><html><body>403 Forbidden</body></html>"))
        assertFalse(ClashSubscriptionParser.isLikelyHtmlErrorPage("proxies:\n  - name: HK\n    type: ss\n"))
    }

    @Test
    fun deduplicatesRepeatedNodeNamesToPreventLazyColumnCrash() {
        val dupJson = """
            {
              "proxies": {
                "QQCord": {
                  "type": "Selector",
                  "now": "自动择优",
                  "all": ["自动择优", "自动择优", "香港 01/IEPL", "香港 01/IEPL"]
                },
                "自动择优": { "type": "URLTest", "history": [] },
                "香港 01/IEPL": { "type": "VLESS", "history": [] }
              }
            }
        """.trimIndent()
        val (_, nodes) = ClashSubscriptionParser.parseProxiesResponse(dupJson, "QQCord")
        assertEquals(2, nodes.size)
        assertEquals(listOf("自动择优", "香港 01/IEPL"), nodes.map { it.name })
    }
}
