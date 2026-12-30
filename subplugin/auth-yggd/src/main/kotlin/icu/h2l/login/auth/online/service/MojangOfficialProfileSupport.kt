/*
 * This file is part of HyperZoneLogin, licensed under the GNU Affero General Public License v3.0 or later.
 *
 * Copyright (C) ksqeib (庆灵) <ksqeib@qq.com>
 * Copyright (C) contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 */

package icu.h2l.login.auth.online.service

import com.google.gson.JsonParser
import icu.h2l.login.auth.online.config.EntryConfig
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.*

/**
 * 微软正版（Mojang SessionServer）来源校验与最新昵称查询工具。
 *
 * 信任锚点固定在 `https://sessionserver.mojang.com`，不依赖可随意命名的 `entryId`。
 */
object MojangOfficialProfileSupport {
    private const val MOJANG_SESSION_HOST = "sessionserver.mojang.com"
    private const val MOJANG_HAS_JOINED_PATH = "/session/minecraft/hasJoined"
    private const val MOJANG_PROFILE_URL_PREFIX = "https://sessionserver.mojang.com/session/minecraft/profile/"

    /**
     * 校验入口配置是否指向真实的 Mojang 官方 SessionServer `hasJoined` 端点。
     */
    fun isMojangOfficialEntry(config: EntryConfig): Boolean {
        return isMojangOfficialHasJoinedUrl(config.yggdrasil.url)
    }

    /**
     * 严格校验 `hasJoined` URL：`https://sessionserver.mojang.com(:443)/session/minecraft/hasJoined?...`。
     */
    fun isMojangOfficialHasJoinedUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return false
        }
        val uri = runCatching {
            // 替换查询参数占位符，避免 URI.create 因 `{username}` 等花括号抛出非法字符异常
            URI.create(trimmed.replace("{", "").replace("}", ""))
        }.getOrNull() ?: return false

        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        val port = uri.port
        val path = uri.path ?: return false

        return scheme == "https" &&
            host == MOJANG_SESSION_HOST &&
            (port == -1 || port == 443) &&
            path == MOJANG_HAS_JOINED_PATH
    }

    /**
     * 固定向 Mojang 官方 SessionServer 查询指定正版 UUID 的最新昵称。
     */
    fun fetchLatestProfileName(
        officialUuid: UUID,
        yggdrasilConfig: EntryConfig.YggdrasilAuthConfig,
    ): String {
        val undashedUuid = officialUuid.toString().replace("-", "")
        val targetUri = URI.create("$MOJANG_PROFILE_URL_PREFIX$undashedUuid")
        val timeout = Duration.ofMillis(yggdrasilConfig.timeout.coerceAtLeast(1000).toLong())
        val client = buildHttpClient(yggdrasilConfig.proxy, timeout)
        val request = HttpRequest.newBuilder(targetUri)
            .GET()
            .timeout(timeout)
            .build()

        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) {
            throw IllegalStateException("Mojang profile API returned HTTP ${response.statusCode()} for $officialUuid")
        }
        val json = JsonParser.parseString(response.body()).asJsonObject
        val name = json.get("name")?.takeUnless { it.isJsonNull }?.asString?.trim()
        if (name.isNullOrEmpty()) {
            throw IllegalStateException("Mojang profile API response missing name for $officialUuid")
        }
        return name
    }

    private fun buildHttpClient(
        proxyConfig: EntryConfig.ProxyConfig,
        timeout: Duration,
    ): HttpClient {
        val builder = HttpClient.newBuilder().connectTimeout(timeout)
        val proxyType = when (proxyConfig.type.trim().uppercase(Locale.ROOT)) {
            "HTTP" -> Proxy.Type.HTTP
            "SOCKS" -> Proxy.Type.SOCKS
            else -> Proxy.Type.DIRECT
        }
        if (proxyType != Proxy.Type.DIRECT && proxyConfig.hostname.isNotBlank() && proxyConfig.port in 1..65535) {
            val proxy = Proxy(proxyType, InetSocketAddress(proxyConfig.hostname.trim(), proxyConfig.port))
            builder.proxy(ProxySelector.of(proxy.address() as InetSocketAddress))
            if (proxyConfig.username.isNotBlank()) {
                val user = proxyConfig.username
                val pass = proxyConfig.password.toCharArray()
                builder.authenticator(object : Authenticator() {
                    override fun getPasswordAuthentication(): PasswordAuthentication {
                        return PasswordAuthentication(user, pass)
                    }
                })
            }
        }
        return builder.build()
    }
}
