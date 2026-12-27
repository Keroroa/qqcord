package me.lampu.lampcord.shared.clash

/**
 * Platform controller for the embedded mihomo (Clash.Meta) proxy core process.
 */
expect object ClashCoreController {
    val isSupported: Boolean
    val isRunning: Boolean
    val controllerSecret: String

    fun hasSavedSubscription(): Boolean
    fun saveSubscriptionPayload(rawContent: String): Result<Unit>
    fun restoreSubscriptionBackup(): Boolean
    fun start(mixedPort: Int, controllerPort: Int, skipCertVerify: Boolean = false): Result<Unit>
    fun stop()
    fun updateNotificationNode(nodeName: String)
    fun appendLog(line: String)
    fun recentLogs(): List<String>
}

/**
 * Generates a CMFA / FlClash-compliant mihomo (Clash.Meta) config YAML for Android:
 * - Plain UDP IP DNS listed first in `default-nameserver`, `proxy-server-nameserver`, and `nameserver`
 *   so proxy server hostnames resolve fast even on restrictive mobile networks, with DoH secondary.
 * - `find-process-mode: off` (avoids unprivileged Android netlink errors) + `global-client-fingerprint: chrome`.
 * - Native mihomo `url-test` group (`自动择优`) + `profile.store-selected: true`.
 * - Local-only 127.0.0.1 mixed-port + authenticated external-controller (no VPN permission required).
 */
fun buildMihomoConfigYaml(
    mixedPort: Int,
    controllerPort: Int,
    secret: String,
    providerRelativePath: String = "./providers/sub.yaml",
    skipCertVerify: Boolean = false
): String {
    val providerOverrideBlock = if (skipCertVerify) {
        """
    override:
      skip-cert-verify: true
        """.trimEnd()
    } else {
        ""
    }
    return """
mixed-port: $mixedPort
allow-lan: false
bind-address: 127.0.0.1
mode: rule
log-level: info
ipv6: false
unified-delay: true
tcp-concurrent: true
find-process-mode: off
global-client-fingerprint: chrome
keep-alive-idle: 600
geodata-mode: false
geo-auto-update: false
geox-url:
  mmdb: "https://testingcf.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/country-lite.mmdb"
  geoip: "https://testingcf.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.dat"
  geosite: "https://testingcf.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat"
external-controller: 127.0.0.1:$controllerPort
secret: "$secret"
profile:
  store-selected: true
dns:
  enable: true
  ipv6: false
  enhanced-mode: redir-host
  default-nameserver:
    - 223.5.5.5
    - 119.29.29.29
    - 114.114.114.114
  proxy-server-nameserver:
    - 223.5.5.5
    - 119.29.29.29
    - 114.114.114.114
  nameserver:
    - 223.5.5.5
    - 119.29.29.29
    - https://223.5.5.5/dns-query
    - https://1.12.12.12/dns-query
    - 8.8.8.8
proxy-providers:
  sub:
    type: file
    path: $providerRelativePath$providerOverrideBlock
    health-check:
      enable: false
proxy-groups:
  - name: QQCord
    type: select
    proxies:
      - 自动择优
    use:
      - sub
  - name: 自动择优
    type: url-test
    use:
      - sub
    url: http://www.gstatic.com/generate_204
    interval: 300
    timeout: 6000
    tolerance: 50
    lazy: true
rules:
  - MATCH,QQCord
""".trimIndent() + "\n"
}
