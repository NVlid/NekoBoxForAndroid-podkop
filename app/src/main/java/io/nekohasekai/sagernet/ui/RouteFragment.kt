package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.RouteProfileUpdater
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.RouteProfile
import io.nekohasekai.sagernet.database.RouteProfileDocument
import io.nekohasekai.sagernet.database.RouteProfiles
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutRouteProfileItemBinding
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.utils.PackageCache
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.QRCodeDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libcore.Libcore
import moe.matsuri.nb4a.net.LocalResolverImpl
import org.json.JSONObject

class RouteFragment : ToolbarFragment(R.layout.layout_route), Toolbar.OnMenuItemClickListener {

    // Profile cards and per-profile actions follow ThroneForAndroid's RouteFragment.
    private val profileAdapter = ProfileAdapter()
    private var profiles = emptyList<RouteProfiles.Summary>()
    private var updatingProfileIds = emptySet<Long>()
    private val profileEditor = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && view != null &&
            result.data?.getLongExtra(RouteProfileActivity.EXTRA_PROFILE_ID, 0) == DataStore.activeRouteProfile
        ) {
            needReload()
        }
    }
    private val scanRoute = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringExtra(ScannerActivity.EXTRA_SCAN_TEXT)?.let { importInput(it) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.menu_route)
        toolbar.inflateMenu(R.menu.add_route_menu)
        toolbar.menu.findItem(R.id.action_scan_route_profile).isVisible =
            requireContext().packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        toolbar.setOnMenuItemClickListener(this)

        val list = view.findViewById<RecyclerView>(R.id.route_list)
        list.layoutManager = FixedLinearLayoutManager(list)
        list.adapter = profileAdapter

        viewLifecycleOwner.lifecycleScope.launch {
            // Finish creating the built-in rules even if the user leaves this tab during setup.
            withContext(Dispatchers.IO + NonCancellable) {
                RouteProfiles.ensureDefault()
                ProfileManager.getRules()
            }
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                RouteProfiles.observeSummaries().collect { summaries ->
                    profiles = summaries
                    showProfiles()
                }
            }
        }
    }

    private fun activeProfileId() = DataStore.activeRouteProfile.takeIf { id ->
        profiles.any { it.profile.id == id }
    } ?: RouteProfile.DEFAULT_ID

    private fun showProfiles() {
        val activeId = activeProfileId()
        val defaultRoute = DataStore.defaultRoute
        profileAdapter.submitList(profiles.map { (profile, ruleCount) ->
            ProfileRow(profile, ruleCount, profile.defaultRoute ?: defaultRoute,
                profile.id == activeId, profile.id in updatingProfileIds)
        })
    }

    private fun selectProfile(profile: RouteProfile) {
        if (profile.id == activeProfileId() || profiles.none { it.profile.id == profile.id }) return
        DataStore.activeRouteProfile = profile.id
        showProfiles()
        needReload()
    }

    private fun openProfile(id: Long) {
        profileEditor.launch(Intent(requireContext(), RouteProfileActivity::class.java)
            .putExtra(RouteProfileActivity.EXTRA_PROFILE_ID, id))
    }

    private fun createProfile(copyFrom: RouteProfile? = null) {
        val name = EditText(requireContext()).apply {
            setSingleLine()
            setHint(R.string.profile_name)
            copyFrom?.let { setText(getString(R.string.route_copy_profile_name, it.displayName())) }
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (copyFrom == null) R.string.route_add_profile else R.string.route_copy_profile)
            .setView(name)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
        dialog.getButton(android.app.Dialog.BUTTON_POSITIVE).setOnClickListener {
            val title = name.text.toString().trim()
            if (title.isEmpty()) {
                name.error = getString(R.string.route_profile_name_required)
                return@setOnClickListener
            }
            dialog.dismiss()
            viewLifecycleOwner.lifecycleScope.launch {
                val id = RouteProfiles.create(title, copyFrom?.id)
                if (id == null) snackbar(R.string.route_profile_missing).show() else openProfile(id)
            }
        }
    }

    private fun deleteProfile(profile: RouteProfile) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.route_delete_profile)
            .setMessage(profile.displayName())
            .setPositiveButton(R.string.yes) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val wasActive = profile.id == activeProfileId()
                    RouteProfiles.delete(profile)
                    showProfiles()
                    if (wasActive) needReload()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showImportDialog(remote: Boolean) {
        val input = EditText(requireContext()).apply {
            if (remote) {
                setSingleLine()
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
                hint = "https://"
            } else {
                minLines = 3
                setText(SagerNet.getClipboardText())
            }
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (remote) R.string.route_import_remote else R.string.route_import_profile)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                importInput(input.text.toString(), remote)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun importInput(text: String, remote: Boolean = false) {
        val value = text.trim()
        try {
            val entries = RouteProfileDocument.remoteEntries(value)
            if (entries != null) {
                chooseRemoteProfile(entries, getString(R.string.route_import_remote))
                return
            }
        } catch (e: IllegalArgumentException) {
            snackbar(R.string.route_remote_link_invalid).show()
            return
        }
        loadDocument {
            if (remote || value.startsWith("https://", true) || value.startsWith("http://", true)) {
                RouteProfileDocument.download(value)
            } else {
                RouteProfileDocument.decode(value)
            }
        }
    }

    private fun chooseRemoteProfile(entries: List<RouteProfileDocument.RemoteEntry>, title: String) {
        if (entries.isEmpty()) {
            snackbar(R.string.route_remote_link_invalid).show()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setItems(entries.map { it.name }.toTypedArray()) { _, index ->
                loadDocument { RouteProfileDocument.download(entries[index].url) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun loadDocument(load: () -> RouteProfileDocument.Document) {
        runOnLifecycleDispatcher {
            try {
                val document = onIoDispatcher { load() }
                onMainDispatcher { if (view != null) confirmImport(document) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMainDispatcher { if (view != null) snackbar(e.readableMessage).show() }
            }
        }
    }

    private fun confirmImport(document: RouteProfileDocument.Document) {
        val profile = document.profile.let {
            it.copy(name = it.name.ifBlank { getString(R.string.route_imported_profile) })
        }
        val details = listOfNotNull(
            profile.remoteDns?.let { "${getString(R.string.remote_dns)}: $it" },
            profile.directDns?.let { "${getString(R.string.direct_dns)}: $it" },
        )
        val automatic = Switch(requireContext()).apply {
            setText(R.string.route_auto_update)
            val padding = dp2px(24)
            setPadding(padding, 0, padding, 0)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.route_import_profile)
            .setMessage((listOf(profile.displayName()) + details).joinToString("\n"))
            .apply { if (profile.sourceUrl != null) setView(automatic) }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val autoUpdate = profile.sourceUrl != null && automatic.isChecked
                runOnLifecycleDispatcher {
                    RouteProfiles.importProfile(profile.copy(autoUpdate = autoUpdate), document.rules)
                    if (autoUpdate) RouteProfileUpdater.schedule()
                    onMainDispatcher { if (view != null) snackbar(R.string.route_profile_import_success).show() }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshRemoteProfiles(profiles: List<RouteProfile>) {
        if (updatingProfileIds.isNotEmpty()) return
        if (profiles.isEmpty()) {
            snackbar(R.string.route_no_remote_profiles).show()
            return
        }
        updatingProfileIds = profiles.mapTo(HashSet()) { it.id }
        showProfiles()
        viewLifecycleOwner.lifecycleScope.launch {
            val updatedIds = HashSet<Long>()
            val failures = mutableListOf<String>()
            try {
                for (profile in profiles) {
                    try {
                        val document = onIoDispatcher { RouteProfileDocument.download(checkNotNull(profile.sourceUrl)) }
                        val id = RouteProfiles.importProfile(document.profile, document.rules, replaceId = profile.id)
                        if (id != null) updatedIds.add(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failures.add("${profile.displayName()}: ${e.readableMessage}")
                    } finally {
                        updatingProfileIds = updatingProfileIds - profile.id
                        showProfiles()
                    }
                }
                val summary = getString(R.string.route_remote_updated, updatedIds.size)
                if (failures.isEmpty()) {
                    if (activeProfileId() in updatedIds && DataStore.serviceState.started) needReload()
                    else snackbar(summary).show()
                } else {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(summary)
                        .setMessage(failures.joinToString("\n"))
                        .setPositiveButton(android.R.string.ok, null)
                        .setOnDismissListener { if (view != null && activeProfileId() in updatedIds) needReload() }
                        .show()
                }
            } finally {
                updatingProfileIds = emptySet()
                showProfiles()
            }
        }
    }

    private fun browseRouteCatalog(country: String? = null) {
        runOnLifecycleDispatcher {
            try {
                if (country == null) {
                    val countries = onIoDispatcher { RouteProfileDocument.countries() }
                    onMainDispatcher {
                        if (view == null) return@onMainDispatcher
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.route_catalog)
                            .setItems(countries.map { it.replace('_', ' ') }.toTypedArray()) { _, index ->
                                browseRouteCatalog(countries[index])
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                } else {
                    val entries = onIoDispatcher { RouteProfileDocument.catalog(country) }
                    onMainDispatcher {
                        if (view != null) chooseRemoteProfile(entries, country.replace('_', ' '))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMainDispatcher { if (view != null) snackbar(e.readableMessage).show() }
            }
        }
    }

    private fun shareProfile(profile: RouteProfile) {
        runOnLifecycleDispatcher {
            try {
                val json = RouteProfileDocument.encode(profile, SagerDatabase.rulesDao.rulesForProfile(profile.id))
                onMainDispatcher {
                    if (view == null) return@onMainDispatcher
                    val link = RouteProfileDocument.shareLink(json)
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.share)
                        .setItems(arrayOf(getString(R.string.action_export_clipboard), getString(R.string.route_share_qr))) { _, choice ->
                            if (choice == 0) {
                                SagerNet.trySetPrimaryClip(json)
                            } else if (link.length <= 1_800) {
                                QRCodeDialog(link, profile.displayName()).show(parentFragmentManager, null)
                            } else {
                                snackbar(getString(R.string.route_qr_too_large)).show()
                            }
                        }
                        .show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMainDispatcher { if (view != null) snackbar(e.readableMessage).show() }
            }
        }
    }

    private fun showRouteTester() {
        val service = (activity as? MainActivity)?.connection?.service.takeIf { DataStore.serviceState.connected }
        val context = requireContext()
        val fields = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = dp2px(24)
            setPadding(padding, 0, padding, 0)
        }
        val host = EditText(context).apply {
            setSingleLine()
            setHint(R.string.route_test_host)
        }
        val port = EditText(context).apply {
            setSingleLine()
            setHint(R.string.server_port)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("443")
        }
        val protocol = EditText(context).apply {
            setSingleLine()
            setHint(R.string.route_test_protocol)
        }
        val packageName = EditText(context).apply {
            setSingleLine()
            setHint(R.string.route_test_package)
        }
        val udp = Switch(context).apply { text = "UDP" }
        val running = Switch(context).apply {
            setText(R.string.route_tester_running)
            isChecked = service != null
            isEnabled = service != null
        }
        for (field in listOf(host, port, protocol, packageName, udp, running)) fields.addView(field)

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.route_tester)
            .setMessage(R.string.route_tester_scope)
            .setView(fields)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
        dialog.getButton(android.app.Dialog.BUTTON_POSITIVE).setOnClickListener {
            val destination = host.text.toString().trim()
            val destinationPort = port.text.toString().toIntOrNull()
            if (destination.isEmpty()) {
                host.error = getString(R.string.route_test_host)
                return@setOnClickListener
            }
            if (destinationPort == null || destinationPort !in 1..65535) {
                port.error = getString(R.string.server_port)
                return@setOnClickListener
            }
            val network = if (udp.isChecked) "udp" else "tcp"
            val applicationProtocol = protocol.text.toString().trim().lowercase()
            val androidPackage = packageName.text.toString().trim()
            val useRunning = running.isChecked
            dialog.dismiss()
            runOnLifecycleDispatcher {
                val message = try {
                    if (useRunning && service != null) {
                        service.matchRoute(destination, destinationPort, network, applicationProtocol, androidPackage)
                    } else {
                        matchSavedRoute(destination, destinationPort, network, applicationProtocol, androidPackage)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.readableMessage
                }
                onMainDispatcher {
                    if (view == null) return@onMainDispatcher
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.route_tester)
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    private fun matchSavedRoute(host: String, port: Int, network: String, protocol: String, packageName: String): String {
        val proxy = ProfileManager.getProfile(DataStore.selectedProxy)?.takeUnless { it.type == ProxyEntity.TYPE_CONFIG }
            ?: SagerDatabase.proxyDao.getAll().firstOrNull { it.type != ProxyEntity.TYPE_CONFIG }
            ?: error(getString(R.string.route_tester_needs_proxy))
        val uid = if (packageName.isEmpty()) -1 else {
            PackageCache.awaitLoadSync()
            requireNotNull(PackageCache[packageName]) { packageName }
        }
        val inbound = if (DataStore.serviceMode == Key.MODE_VPN) "tun-in" else "mixed-in"
        val config = JSONObject(buildConfig(proxy, forExport = true).config).apply {
            // The test should neither start a VPN nor bind an inbound or API listener.
            for (key in listOf("inbounds", "experimental", "services", "ntp")) remove(key)
        }
        return Libcore.matchRouteConfig(
            config.toString(), LocalResolverImpl, host, port, network, protocol, inbound, packageName, uid
        )
    }

    override fun onDestroyView() {
        view?.findViewById<RecyclerView>(R.id.route_list)?.adapter = null
        super.onDestroyView()
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_new_route_profile -> createProfile()
            R.id.action_import_route_profile -> showImportDialog(remote = false)
            R.id.action_import_remote_route_profile -> showImportDialog(remote = true)
            R.id.action_refresh_remote_route_profiles -> refreshRemoteProfiles(
                profiles.map { it.profile }.filter { it.sourceUrl != null }
            )
            R.id.action_browse_route_catalog -> browseRouteCatalog()
            R.id.action_test_route_profile -> showRouteTester()
            R.id.action_scan_route_profile -> scanRoute.launch(Intent(requireContext(), ScannerActivity::class.java).apply {
                putExtra(ScannerActivity.EXTRA_RETURN_TEXT, true)
            })
            R.id.action_manage_assets -> {
                startActivity(Intent(requireContext(), AssetsActivity::class.java))
            }
            else -> return false
        }
        return true
    }

    private data class ProfileRow(
        val profile: RouteProfile,
        val ruleCount: Int,
        val defaultRoute: String,
        val active: Boolean,
        val updating: Boolean,
    )

    private inner class ProfileAdapter : ListAdapter<ProfileRow, ProfileHolder>(object : DiffUtil.ItemCallback<ProfileRow>() {
        override fun areItemsTheSame(old: ProfileRow, new: ProfileRow) = old.profile.id == new.profile.id
        override fun areContentsTheSame(old: ProfileRow, new: ProfileRow) = old == new
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ProfileHolder(LayoutRouteProfileItemBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: ProfileHolder, position: Int) = holder.bind(getItem(position))
    }

    private inner class ProfileHolder(private val binding: LayoutRouteProfileItemBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: ProfileRow) {
            val profile = row.profile
            binding.profileName.text = profile.displayName()
            binding.profileName.setTypeface(null, if (row.active) Typeface.BOLD else Typeface.NORMAL)
            binding.activeMark.isVisible = row.active
            val count = resources.getQuantityString(R.plurals.route_rule_count, row.ruleCount, row.ruleCount)
            binding.profileSummary.text = getString(R.string.route_profile_summary,
                getString(if (row.defaultRoute == "direct") R.string.route_bypass else R.string.route_proxy), count)
            binding.profileRemote.isVisible = profile.sourceUrl != null
            binding.profileRemote.setText(if (profile.autoUpdate) R.string.route_remote_auto else R.string.route_remote_manual)
            binding.updateProgress.isVisible = row.updating
            itemView.setOnClickListener { selectProfile(profile) }
            binding.edit.setOnClickListener { openProfile(profile.id) }
            binding.options.setOnClickListener { anchor ->
                PopupMenu(anchor.context, anchor).apply {
                    inflate(R.menu.route_profile_item_menu)
                    menu.findItem(R.id.action_refresh_route_profile).apply {
                        isVisible = profile.sourceUrl != null
                        isEnabled = !row.updating
                    }
                    menu.findItem(R.id.action_delete_route_profile).isVisible = profile.id != RouteProfile.DEFAULT_ID
                    setOnMenuItemClickListener { item ->
                        when (item.itemId) {
                            R.id.action_copy_route_profile -> createProfile(copyFrom = profile)
                            R.id.action_share_route_profile -> shareProfile(profile)
                            R.id.action_refresh_route_profile -> refreshRemoteProfiles(listOf(profile))
                            R.id.action_delete_route_profile -> deleteProfile(profile)
                            else -> return@setOnMenuItemClickListener false
                        }
                        true
                    }
                    show()
                }
            }
        }
    }
}
