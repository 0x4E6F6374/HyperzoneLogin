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

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MojangOfficialProfileSupportTest {

    @Test
    fun `accepts only exact Mojang official https hasJoined endpoint`() {
        assertTrue(
            MojangOfficialProfileSupport.isMojangOfficialHasJoinedUrl(
                "https://sessionserver.mojang.com/session/minecraft/hasJoined?username={username}&serverId={serverId}{ip}"
            )
        )
        assertTrue(
            MojangOfficialProfileSupport.isMojangOfficialHasJoinedUrl(
                "https://SESSIONServer.MOJANG.COM:443/session/minecraft/hasJoined?username={username}&serverId={serverId}"
            )
        )
    }

    @Test
    fun `rejects non-Mojang, insecure, custom port, or spoofed urls`() {
        assertFalse(MojangOfficialProfileSupport.isMojangOfficialHasJoinedUrl(""))
        assertFalse(
            MojangOfficialProfileSupport.isMojangOfficialHasJoinedUrl(
                "http://sessionserver.mojang.com/session/minecraft/hasJoined?username={username}&serverId={serverId}"
            )
        )
        assertFalse(
            MojangOfficialProfileSupport.isMojangOfficialHasJoinedUrl(
                "https://sessionserver.mojang.com:8443/session/minecraft/hasJoined?username={username}&serverId={serverId}"
            )
        )
        assertFalse(
            MojangOfficialProfileSupport.isMojangOfficialHasJoinedUrl(
                "https://sessionserver.mojang.com.evil.example/session/minecraft/hasJoined?username={username}"
            )
        )
        assertFalse(
            MojangOfficialProfileSupport.isMojangOfficialHasJoinedUrl(
                "https://littleskin.cn/api/yggdrasil/sessionserver/session/minecraft/hasJoined?username={username}&serverId={serverId}"
            )
        )
        assertFalse(
            MojangOfficialProfileSupport.isMojangOfficialHasJoinedUrl(
                "https://authserver.ely.by/session/hasJoined?username={username}&serverId={serverId}"
            )
        )
        assertFalse(
            MojangOfficialProfileSupport.isMojangOfficialHasJoinedUrl(
                "https://sessionserver.mojang.com/other/path"
            )
        )
    }
}
