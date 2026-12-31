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

package icu.h2l.login.auth.online.listener

import com.velocitypowered.api.event.Subscribe
import icu.h2l.api.event.profile.InGameProfileNameRefreshEvent
import icu.h2l.api.log.warn
import icu.h2l.login.auth.online.config.EntryConfig
import icu.h2l.login.auth.online.db.EntryDatabaseHelper
import icu.h2l.login.auth.online.manager.EntryConfigManager
import icu.h2l.login.auth.online.service.MojangOfficialProfileSupport
import java.util.*

/**
 * 响应显式 `/hzl user syncname` 请求的监听器。
 *
 * 严格限定仅从通过 [MojangOfficialProfileSupport.isMojangOfficialEntry] 校验的微软正版入口
 * 查询最新昵称（固定请求 `https://sessionserver.mojang.com/session/minecraft/profile/<uuid>`）。
 */
class MojangNameRefreshListener(
    private val entryConfigManager: EntryConfigManager,
    private val entryDatabaseHelper: EntryDatabaseHelper,
    private val nameFetcher: (UUID, EntryConfig.YggdrasilAuthConfig) -> String = MojangOfficialProfileSupport::fetchLatestProfileName,
) {
    @Subscribe
    fun onNameRefresh(event: InGameProfileNameRefreshEvent) {
        entryConfigManager.getAllConfigs().values.forEach { config ->
            if (!MojangOfficialProfileSupport.isMojangOfficialEntry(config)) {
                return@forEach
            }
            if (!config.yggdrasil.passYggdrasilUuidToProfileResolve) {
                return@forEach
            }
            val entryId = config.id.lowercase(Locale.ROOT)
            entryDatabaseHelper.findEntriesByProfileId(entryId, event.userUUID).forEach { record ->
                val latestName = try {
                    nameFetcher(record.uuid, config.yggdrasil)
                } catch (throwable: Throwable) {
                    val reason = "entry=$entryId, uuid=${record.uuid}: ${throwable.message ?: throwable.javaClass.simpleName}"
                    warn { "查询微软正版最新昵称失败: $reason" }
                    event.recordFailure(reason)
                    return@forEach
                }
                event.contribute(
                    InGameProfileNameRefreshEvent.RefreshCandidate(
                        channel = "yggdrasil",
                        entryId = entryId,
                        uuid = record.uuid,
                        latestName = latestName,
                        onRenamed = { updatedName ->
                            entryDatabaseHelper.updateEntryName(entryId, record.uuid, updatedName)
                        },
                    )
                )
            }
        }
    }
}
