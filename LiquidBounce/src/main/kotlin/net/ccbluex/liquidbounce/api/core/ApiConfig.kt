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
package net.ccbluex.liquidbounce.api.core

import net.ccbluex.liquidbounce.utils.client.logger
import org.apache.commons.lang3.RandomStringUtils

class ApiConfig(
    val url: String,
    @Suppress("unused")
    val secure: Boolean = url.startsWith("https://"),
    val sessionToken: String
) {

    val apiEndpointV1 = "$url/api/v1"
    val apiEndpointV3 = "$url/api/v3"

    companion object {

        /**
         * API URLs for LiquidBounce
         */
        private val API_URLS = arrayOf(
            "https://api.liquidbounce.net",
            "https://api.ccbluex.net",

            // Non-secure connection requires additional confirmation from the user,
            // as they are vulnerable to MITM attacks and data leaks.
            // A VPN or a proxy can be used to secure the connection.
            // TODO: Because we cannot request confirmation from the user, we should not use this URL at all.
            //   The only way to use this URL is to set the property `net.ccbluex.liquidbounce.api.url` to
            //   this URL which the LiquidLauncher does when the user has confirmed it.
            // "http://nossl.api.liquidbounce.net"
        )

        const val CLIENT_CDN = "http://127.0.0.1:9/LiquidBounce"

        const val AUTH_BASE_URL = "http://127.0.0.1:9/application/o"
        const val AUTH_AUTHORIZE_URL = "$AUTH_BASE_URL/authorize/"
        const val AUTH_CLIENT_ID = "disabled"

        /**
         * This makes sense because we want forks to be able to use this API and not only the official client.
         * It also allows us to use API endpoints for legacy on other branches.
         */
        const val API_BRANCH = "nextgen"

        private const val AVATAR_BASE_URL = "http://127.0.0.1:9/avatar"
        const val AVATAR_UUID_URL = "$AVATAR_BASE_URL/%s/100"
        const val AVATAR_USERNAME_URL = "$AVATAR_BASE_URL/%s"

        /**
         * Defines the API environment for LiquidBounce.
         * This should be initialized before the API is used through [net.ccbluex.liquidbounce.LiquidBounce].
         */
        val config by AsyncLazy<ApiConfig> {
            lookup()
        }

        suspend fun lookup(): ApiConfig {
            // Frankenstein: disable all LiquidBounce API traffic.
            return ApiConfig("http://127.0.0.1:9", sessionToken = "disabled")
        }

    }





}
