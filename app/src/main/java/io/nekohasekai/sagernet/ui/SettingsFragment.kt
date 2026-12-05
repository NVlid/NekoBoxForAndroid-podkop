package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.view.View
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commit
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.ListListener

/** Settings menu and sub-screens, adapted from ThroneForAndroid. */
class SettingsFragment : ToolbarFragment(R.layout.layout_config_settings) {

    private val backStackListener = FragmentManager.OnBackStackChangedListener {
        updateToolbar()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        childFragmentManager.addOnBackStackChangedListener(backStackListener)
        if (childFragmentManager.findFragmentById(R.id.settings) == null) {
            childFragmentManager.commit {
                setReorderingAllowed(true)
                replace(R.id.settings, SettingsPreferenceFragment())
            }
        }
        toolbar.setNavigationOnClickListener {
            if (!onBackPressed()) {
                (requireActivity() as MainActivity).binding.drawerLayout.openDrawer(GravityCompat.START)
            }
        }
        updateToolbar()
    }

    override fun onDestroyView() {
        childFragmentManager.removeOnBackStackChangedListener(backStackListener)
        super.onDestroyView()
    }

    internal fun openScreen(key: String) {
        if (childFragmentManager.isStateSaved) return

        childFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.settings, SettingsPreferenceFragment().apply {
                arguments = Bundle().apply {
                    putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, key)
                }
            })
            addToBackStack(null)
        }
    }

    override fun onBackPressed(): Boolean {
        if (childFragmentManager.backStackEntryCount == 0) return false
        childFragmentManager.popBackStack()
        return true
    }

    private fun updateToolbar() {
        val nested = childFragmentManager.backStackEntryCount > 0
        val current = childFragmentManager.findFragmentById(R.id.settings) as? SettingsPreferenceFragment
        toolbar.title = current?.preferenceScreen?.title ?: getString(R.string.settings)
        toolbar.setNavigationIcon(
            if (nested) R.drawable.baseline_arrow_back_24 else R.drawable.ic_navigation_menu
        )
        toolbar.setNavigationContentDescription(
            if (nested) androidx.appcompat.R.string.abc_action_bar_up_description
            else R.string.settings_open_drawer
        )
    }
}
