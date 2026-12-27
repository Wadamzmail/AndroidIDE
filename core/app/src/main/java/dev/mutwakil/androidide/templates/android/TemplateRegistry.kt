/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.templates.android

import android.content.Context
import dev.mutwakil.androidide.templates.plugin.AitTemplate

/*
 * @author Mohammed-baqer-null @ https://github.com/Mohammed-baqer-null
 */

object TemplateRegistry {
	/** The IDE's own templates, then the ones plugins installed. All of them are `.ait` templates. */
	fun getAllTemplates(context: Context): List<Template> = AitTemplate.builtIn(context) + AitTemplate.installed()
}
