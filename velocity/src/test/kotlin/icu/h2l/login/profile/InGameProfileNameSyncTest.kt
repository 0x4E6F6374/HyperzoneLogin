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

package icu.h2l.login.profile

import com.velocitypowered.api.event.EventManager
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.db.InGameProfile
import icu.h2l.api.db.User
import icu.h2l.api.event.profile.InGameProfileNameRefreshEvent
import icu.h2l.api.profile.InGameProfileConflictException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.*
import java.util.concurrent.CompletableFuture

class InGameProfileNameSyncTest {

    @Test
    fun `syncOfficialNames updates matching uuid, skips mismatch, handles conflict and unchanged`() {
        val userUUID = UUID.randomUUID()
        val otherUserUUID = UUID.randomUUID()
        val renameUuid = UUID.randomUUID()
        val unchangedUuid = UUID.randomUUID()
        val conflictUuid = UUID.randomUUID()
        val mismatchUuid = UUID.randomUUID()

        val renameProfile = InGameProfile(UUID.randomUUID(), userUUID, "OldName", renameUuid)
        val unchangedProfile = InGameProfile(UUID.randomUUID(), userUUID, "SameName", unchangedUuid)
        val conflictProfile = InGameProfile(UUID.randomUUID(), userUUID, "ConflictOld", conflictUuid)
        val mismatchProfile = InGameProfile(UUID.randomUUID(), otherUserUUID, "OtherUser", mismatchUuid)

        val userService = mockk<VelocityHyperZoneUserService>()
        every { userService.getUser(userUUID) } returns User(id = userUUID)
        every { userService.findInGameProfileByUuid(renameUuid) } returns renameProfile
        every { userService.findInGameProfileByUuid(unchangedUuid) } returns unchangedProfile
        every { userService.findInGameProfileByUuid(conflictUuid) } returns conflictProfile
        every { userService.findInGameProfileByUuid(mismatchUuid) } returns mismatchProfile
        every { userService.renameInGameProfile(renameProfile.id, "NewName") } returns renameProfile.copy(name = "NewName")
        every { userService.renameInGameProfile(conflictProfile.id, "TakenName") } throws InGameProfileConflictException("name taken")

        var callbackName: String? = null
        var conflictCallbackCalled = false

        val eventManager = mockk<EventManager>()
        every { eventManager.fire(any<InGameProfileNameRefreshEvent>()) } answers {
            val event = firstArg<InGameProfileNameRefreshEvent>()
            event.contribute(
                InGameProfileNameRefreshEvent.RefreshCandidate("yggdrasil", "mojang", renameUuid, "NewName") {
                    callbackName = it
                }
            )
            event.contribute(
                InGameProfileNameRefreshEvent.RefreshCandidate("yggdrasil", "mojang", unchangedUuid, "SameName")
            )
            event.contribute(
                InGameProfileNameRefreshEvent.RefreshCandidate("yggdrasil", "mojang", conflictUuid, "TakenName") {
                    conflictCallbackCalled = true
                }
            )
            event.contribute(
                InGameProfileNameRefreshEvent.RefreshCandidate("yggdrasil", "mojang", mismatchUuid, "StolenName")
            )
            event.recordFailure("timeout")
            CompletableFuture.completedFuture(event)
        }
        val proxy = mockk<ProxyServer>()
        every { proxy.eventManager } returns eventManager

        val syncService = InGameProfileSyncService(proxy, userService)
        val result = syncService.syncOfficialNames(userUUID)

        assertEquals(4, result.scanned)
        assertEquals(1, result.updated)
        assertEquals(1, result.unchanged)
        assertEquals(1, result.skipped)
        assertEquals(1, result.conflicts.size)
        assertEquals(listOf("timeout"), result.failures)
        assertEquals("NewName", callbackName)
        assertEquals(false, conflictCallbackCalled)
        verify(exactly = 1) { userService.renameInGameProfile(renameProfile.id, "NewName") }
        verify(exactly = 0) { userService.renameInGameProfile(mismatchProfile.id, any()) }
    }
}
