/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.handlers

import dev.mutwakil.androidide.completion.kotlin.KotlinStubService
import dev.mutwakil.androidide.lsp.PluginLanguageSupport
import dev.mutwakil.androidide.lsp.api.ILanguageClient
import dev.mutwakil.androidide.lsp.api.ILanguageServerRegistry
import dev.mutwakil.androidide.lsp.java.JavaLanguageServer
import dev.mutwakil.androidide.lsp.kotlin.KotlinLanguageServer
import dev.mutwakil.androidide.lsp.xml.XMLLanguageServer
import dev.mutwakil.androidide.preferences.internal.KotlinPreferences

/**
 *
 * @author Akash Yadav
 */
object LspHandler {
	fun registerLanguageServers() {
		ILanguageServerRegistry.default.apply {
			getServer(JavaLanguageServer.SERVER_ID) ?: register(JavaLanguageServer())
			if (KotlinPreferences.isKotlinLspEnabled) {
				getServer(KotlinLanguageServer.SERVER_ID) ?: register(KotlinLanguageServer())
			}
			getServer(XMLLanguageServer.SERVER_ID) ?: register(XMLLanguageServer())

			val kotlinServer = getServer(KotlinLanguageServer.SERVER_ID) as? KotlinLanguageServer
			val javaServer = getServer(JavaLanguageServer.SERVER_ID) as? JavaLanguageServer
			if (kotlinServer != null && javaServer != null) {
				KotlinStubService.start(kotlinServer, javaServer)
			}
			PluginLanguageSupport.registerServers()
		}
	}

	fun connectClient(client: ILanguageClient) {
		ILanguageServerRegistry.default.connectClient(client)
	}

	fun destroyLanguageServers(isConfigurationChange: Boolean) {
		if (isConfigurationChange) {
			return
		}
		// Before the servers it calls.
		KotlinStubService.stop()
		ILanguageServerRegistry.default.destroy()
	}
}
