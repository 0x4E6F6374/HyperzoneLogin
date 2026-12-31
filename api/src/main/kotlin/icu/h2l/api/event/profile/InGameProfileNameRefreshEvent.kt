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

package icu.h2l.api.event.profile

import com.velocitypowered.api.event.annotation.AwaitingEvent
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 显式正版昵称刷新事件。
 *
 * 只有经过微软官方 SessionServer（`https://sessionserver.mojang.com`）校验的渠道才应贡献候选；
 * 核心层会严格校验 `InGameProfile.uuid == candidate.uuid` 且归属当前 [userUUID]，
 * 通过冲突检查后仅更新 `name` / `name_lower`，不修改 `uuid`。
 *
 * @property userUUID 目标 HZL 账号 ID
 */
@AwaitingEvent
class InGameProfileNameRefreshEvent(
    val userUUID: UUID,
) {
    /**
     * 一条来自微软正版验证渠道的昵称刷新候选。
     *
     * @property channel 渠道标识（如 `yggdrasil`）
     * @property entryId 入口标识（如 `mojang`）
     * @property uuid 正版账号 UUID（必须与 `InGameProfile.uuid` 完全一致）
     * @property latestName 从 Mojang 官方 SessionServer 获取到的最新昵称
     * @property onRenamed 核心成功更新 `InGameProfile` 后执行的回调（用于同步渠道自身入口表）
     */
    data class RefreshCandidate(
        val channel: String,
        val entryId: String,
        val uuid: UUID,
        val latestName: String,
        val onRenamed: ((String) -> Unit)? = null,
    )

    private val collected = CopyOnWriteArrayList<RefreshCandidate>()
    private val failures = CopyOnWriteArrayList<String>()

    /**
     * 提交一条正版昵称刷新候选。
     */
    fun contribute(candidate: RefreshCandidate) {
        collected += candidate
    }

    /**
     * 记录一次查询失败（如 Mojang API 超时或异常），供命令结果向用户反馈。
     */
    fun recordFailure(reason: String) {
        failures += reason
    }

    /**
     * 读取当前已收集到的全部候选。
     */
    fun candidates(): List<RefreshCandidate> = collected.toList()

    /**
     * 读取查询过程中记录的失败信息。
     */
    fun failures(): List<String> = failures.toList()
}
