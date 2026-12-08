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
package net.ccbluex.liquidbounce.frankenstein.auth

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.util.FormattedCharSequence
import org.lwjgl.glfw.GLFW

/**
 * Lightweight native Minecraft password screen for pre-join & in-game User Vault initialization,
 * unlocking, and locking. Masks characters visually (`••••••`) and auto-resumes pending logins
 * upon unlock.
 */
class AuthVaultScreen(
    private val parent: Screen?,
) : Screen(Component.literal("MeteorBounce Auth Vault")) {

    private var passwordBox: EditBox? = null
    private var confirmBox: EditBox? = null
    private var cachedStateText: String = ""
    private var statusMessage: String = ""
    private var statusColor: Int = COLOR_MUTED

    override fun init() {
        clearWidgets()
        refreshCachedState()
        val vault = ServerAuthVaults.active
        val initialized = vault.isUserVaultInitialized()
        val unlocked = vault.isUserVaultUnlocked()
        val cx = width / 2
        val baseY = (height / 2) - 56

        if (!unlocked) {
            val pwBox = createMaskedBox(cx - FIELD_WIDTH / 2, baseY + 26, "Master Password")
            passwordBox = addRenderableWidget(pwBox)
            setInitialFocus(pwBox)

            if (!initialized) {
                val cfBox = createMaskedBox(cx - FIELD_WIDTH / 2, baseY + 54, "Confirm Master Password")
                confirmBox = addRenderableWidget(cfBox)
            } else {
                confirmBox = null
            }

            val actionY = if (initialized) baseY + 58 else baseY + 86
            val actionLabel = if (initialized) "Unlock Vault" else "Initialize Vault"
            addRenderableWidget(
                Button.builder(Component.literal(actionLabel)) { submitUnlockOrInit() }
                    .bounds(cx - BTN_HALF_W, actionY, BTN_FULL_W, BTN_HEIGHT)
                    .build(),
            )
            addRenderableWidget(
                Button.builder(Component.literal("Back")) { onClose() }
                    .bounds(cx - BTN_HALF_W, actionY + 26, BTN_FULL_W, BTN_HEIGHT)
                    .build(),
            )
        } else {
            passwordBox = null
            confirmBox = null
            addRenderableWidget(
                Button.builder(Component.literal("Lock User Vault")) {
                    vault.lockUserVault()
                    statusMessage = "User Vault locked and memory wiped."
                    statusColor = COLOR_INFO
                    rebuildWidgets()
                }
                    .bounds(cx - BTN_HALF_W, baseY + 46, BTN_FULL_W, BTN_HEIGHT)
                    .build(),
            )
            addRenderableWidget(
                Button.builder(Component.literal("Done")) { onClose() }
                    .bounds(cx - BTN_HALF_W, baseY + 74, BTN_FULL_W, BTN_HEIGHT)
                    .build(),
            )
        }
    }

    override fun keyPressed(input: KeyEvent): Boolean {
        if (input.input() == GLFW.GLFW_KEY_ENTER || input.input() == GLFW.GLFW_KEY_KP_ENTER) {
            if (!ServerAuthVaults.active.isUserVaultUnlocked()) {
                submitUnlockOrInit()
                return true
            }
        }
        return super.keyPressed(input)
    }

    override fun onClose() {
        clearInputs()
        minecraft?.gui?.setScreen(parent)
    }

    override fun removed() {
        clearInputs()
        super.removed()
    }

    override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        context.fill(0, 0, width, height, 0xD80A0814.toInt())
        val cx = width / 2
        val baseY = (height / 2) - 56
        val cardLeft = cx - CARD_HALF_W
        val cardTop = baseY - 22
        val cardRight = cx + CARD_HALF_W
        val cardBottom = baseY + 148
        context.fill(cardLeft, cardTop, cardRight, cardBottom, 0xEC120E20.toInt())
        context.fill(cardLeft, cardTop, cardRight, cardTop + 2, 0xFF8B5CF6.toInt())

        super.extractRenderState(context, mouseX, mouseY, delta)

        context.centeredText(font, Component.literal("§d✦ §lMeteorBounce §fAuth Vault"), cx, baseY - 12, 0xFFFFFFFF.toInt())
        context.centeredText(font, Component.literal(cachedStateText), cx, baseY + 6, COLOR_MUTED)
        if (statusMessage.isNotEmpty()) {
            context.centeredText(font, Component.literal(statusMessage), cx, cardBottom - 16, statusColor)
        }
    }

    private fun refreshCachedState() {
        val vault = ServerAuthVaults.active
        val mcpCount = runCatching { vault.mcpEntryCount() }.getOrDefault(0)
        cachedStateText = when {
            vault.isUserVaultUnlocked() -> {
                val uCount = vault.userEntryCount() ?: 0
                "Unlocked · User: $uCount · MCP: $mcpCount"
            }
            vault.isUserVaultInitialized() -> {
                val pending = vault.pendingUserSaveCount()
                val suffix = if (pending > 0) " · $pending pending save(s)" else ""
                "Locked · MCP Vault: $mcpCount account(s)$suffix"
            }
            else -> "Not initialized · Set a master password for AES-256-GCM User Vault"
        }
    }

    private fun createMaskedBox(x: Int, y: Int, placeholder: String): EditBox {
        val box = EditBox(font, x, y, FIELD_WIDTH, 20, Component.literal(placeholder))
        box.setMaxLength(MAX_MASTER_LEN)
        box.setHint(Component.literal(placeholder))
        box.addFormatter { text, _ ->
            FormattedCharSequence.forward("•".repeat(text.length), Style.EMPTY)
        }
        return box
    }

    private fun submitUnlockOrInit() {
        val vault = ServerAuthVaults.active
        val rawPw = passwordBox?.value ?: ""
        if (rawPw.isEmpty()) {
            statusMessage = "Master password cannot be empty."
            statusColor = COLOR_ERROR
            return
        }
        val pwChars = rawPw.toCharArray()
        try {
            if (!vault.isUserVaultInitialized()) {
                val confirm = confirmBox?.value ?: ""
                if (rawPw != confirm) {
                    statusMessage = "Passwords do not match."
                    statusColor = COLOR_ERROR
                    return
                }
                vault.initializeUserVault(pwChars)
                clearInputs()
                statusMessage = "User Vault initialized & unlocked."
                statusColor = COLOR_OK
                ServerAuthController.onUserVaultUnlocked()
                rebuildWidgets()
            } else {
                val ok = vault.unlockUserVault(pwChars)
                clearInputs()
                if (ok) {
                    statusMessage = "User Vault unlocked."
                    statusColor = COLOR_OK
                    ServerAuthController.onUserVaultUnlocked()
                    if (parent == null) {
                        onClose()
                    } else {
                        rebuildWidgets()
                    }
                } else {
                    statusMessage = "Wrong master password."
                    statusColor = COLOR_ERROR
                }
            }
        } catch (@Suppress("TooGenericExceptionCaught") err: Exception) {
            clearInputs()
            statusMessage = err.message ?: "Vault operation failed."
            statusColor = COLOR_ERROR
        } finally {
            AuthVaultCrypto.zeroize(pwChars)
        }
    }

    private fun clearInputs() {
        passwordBox?.value = ""
        confirmBox?.value = ""
    }

    private companion object {
        const val FIELD_WIDTH = 220
        const val BTN_FULL_W = 220
        const val BTN_HALF_W = 110
        const val BTN_HEIGHT = 20
        const val CARD_HALF_W = 184
        const val MAX_MASTER_LEN = 128
        const val COLOR_MUTED = 0xFFB8B0D0.toInt()
        const val COLOR_OK = 0xFF4ADE80.toInt()
        const val COLOR_ERROR = 0xFFF87171.toInt()
        const val COLOR_INFO = 0xFFC4B5FD.toInt()
    }
}
