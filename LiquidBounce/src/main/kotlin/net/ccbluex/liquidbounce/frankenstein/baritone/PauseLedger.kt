/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */

package net.ccbluex.liquidbounce.frankenstein.baritone

/**
 * Who is holding Baritone paused. Holds are per owner (pausing twice needs one resume) and keep
 * the order owners paused in. Baritone runs only when nobody holds a pause.
 */
class PauseLedger {

    data class Hold(val owner: String, val reason: String)

    private val byOwner = LinkedHashMap<String, String>()

    @Synchronized
    fun pause(owner: String, reason: String) {
        byOwner[owner] = reason
    }

    @Synchronized
    fun resume(owner: String) {
        byOwner.remove(owner)
    }

    @Synchronized
    fun releaseWhere(predicate: (String) -> Boolean) {
        byOwner.keys.removeIf(predicate)
    }

    @Synchronized
    fun releaseAll() {
        byOwner.clear()
    }

    val holds: List<Hold>
        @Synchronized get() = byOwner.map { (owner, reason) -> Hold(owner, reason) }

    val isPaused: Boolean
        @Synchronized get() = byOwner.isNotEmpty()

    @Synchronized
    fun isHeldBy(owner: String) = owner in byOwner
}
