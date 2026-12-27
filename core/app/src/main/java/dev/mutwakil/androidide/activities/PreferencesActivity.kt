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
package dev.mutwakil.androidide.activities

import dev.mutwakil.androidide.preferences.pluginSettingsPreferences
import dev.mutwakil.androidide.preferences.PluginSettingsEntryPreference
import android.os.Bundle
import android.view.View
import androidx.core.graphics.Insets
import androidx.fragment.app.Fragment
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.app.EdgeToEdgeIDEActivity
import dev.mutwakil.androidide.databinding.ActivityPreferencesBinding
import dev.mutwakil.androidide.fragments.IDEPreferencesFragment
import dev.mutwakil.androidide.preferences.addRootPreferences
import dev.mutwakil.androidide.preferences.IDEPreferences as prefs

class PreferencesActivity : EdgeToEdgeIDEActivity() {

  private var _binding: ActivityPreferencesBinding? = null
  private val binding: ActivityPreferencesBinding
    get() = checkNotNull(_binding) { "Activity has been destroyed" }

  private val rootFragment by lazy {
    IDEPreferencesFragment()
  }

  /** The plugin rows in the tree on screen: they can change while this screen is in the background. */
  private var contributedPreferences: List<PluginSettingsEntryPreference>? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    setSupportActionBar(binding.toolbar)
    supportActionBar!!.setTitle(R.string.ide_preferences)
    supportActionBar!!.setDisplayHomeAsUpEnabled(true)

    binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

    if (savedInstanceState != null) {
      return
    }

    loadRootFragment(rootFragment)
  }

  override fun onResume() {
    super.onResume()
    // Only while the root screen is showing: rebuilding it would pop the user out of a sub-screen.
    val rows = contributedPreferences ?: return
    if (supportFragmentManager.backStackEntryCount == 0 && rows != pluginSettingsPreferences()) {
      loadRootFragment(IDEPreferencesFragment())
    }
  }

  private fun loadRootFragment(fragment: IDEPreferencesFragment) {
    contributedPreferences = pluginSettingsPreferences()

    (prefs.children as MutableList?)?.clear()

    prefs.addRootPreferences()

    val args = Bundle()
    args.putParcelableArrayList(
      IDEPreferencesFragment.EXTRA_CHILDREN,
      ArrayList(prefs.children)
    )

    fragment.arguments = args
    loadFragment(fragment)
  }

  override fun onApplySystemBarInsets(insets: Insets) {
    _binding?.apply {
      toolbar.setPadding(
        toolbar.paddingLeft + insets.left,
        toolbar.paddingTop,
        toolbar.paddingRight + insets.right,
        toolbar.paddingBottom
      )

      fragmentContainerParent.setPadding(
        fragmentContainerParent.paddingLeft + insets.left,
        fragmentContainerParent.paddingTop,
        fragmentContainerParent.paddingRight + insets.right,
        fragmentContainerParent.paddingBottom
      )
    }
  }

  override fun bindLayout(): View {
    _binding = ActivityPreferencesBinding.inflate(
      layoutInflater
    )
    return binding.root
  }

  private fun loadFragment(fragment: Fragment) {
    super.loadFragment(fragment, binding.fragmentContainer.id)
  }

  override fun onDestroy() {
    super.onDestroy()
    _binding = null
  }
}
