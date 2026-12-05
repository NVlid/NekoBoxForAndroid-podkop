package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.ItemTouchHelper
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
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutRouteItemBinding
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.utils.PackageCache
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import kotlinx.coroutines.CancellationException
import libcore.Libcore
import moe.matsuri.nb4a.net.LocalResolverImpl
import org.json.JSONObject

class RouteFragment : ToolbarFragment(R.layout.layout_route), Toolbar.OnMenuItemClickListener {

    lateinit var activity: MainActivity
    lateinit var ruleListView: RecyclerView
    lateinit var ruleAdapter: RuleAdapter
    lateinit var undoManager: UndoSnackbarManager<RuleEntity>
    private lateinit var defaultRouteValue: TextView
    private lateinit var profileButton: TextView
    private val scanRoute = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringExtra(ScannerActivity.EXTRA_SCAN_TEXT)?.let { text ->
            loadDocument { RouteProfileDocument.decode(text) }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        activity = requireActivity() as MainActivity

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.menu_route)
        toolbar.inflateMenu(R.menu.add_route_menu)
        toolbar.setOnMenuItemClickListener(this)

        defaultRouteValue = view.findViewById(R.id.default_route_value)
        profileButton = view.findViewById(R.id.active_route_profile)
        profileButton.setOnClickListener { chooseProfile() }
        updateDefaultRouteValue()
        view.findViewById<View>(R.id.default_route_button).setOnClickListener {
            showDefaultRouteDialog()
        }

        ruleListView = view.findViewById(R.id.route_list)
        ruleListView.layoutManager = FixedLinearLayoutManager(ruleListView)
        ruleAdapter = RuleAdapter()
        ProfileManager.addListener(ruleAdapter)
        ruleListView.adapter = ruleAdapter
        undoManager = UndoSnackbarManager(activity, ruleAdapter)

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START) {

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val index = viewHolder.bindingAdapterPosition
                if (index == RecyclerView.NO_POSITION) return
                ruleAdapter.remove(index)
                undoManager.remove(index to (viewHolder as RuleAdapter.RuleHolder).rule)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                ruleAdapter.move(from, to)
                return true
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                ruleAdapter.commitMove()
            }
        }).attachToRecyclerView(ruleListView)
    }

    override fun onResume() {
        super.onResume()
        if (::defaultRouteValue.isInitialized) updateDefaultRouteValue()
    }

    private fun updateDefaultRouteValue() {
        val profile = RouteProfiles.active()
        profileButton.text = getString(R.string.route_current_profile, profile.displayName())
        val entries = resources.getStringArray(R.array.default_route_entries)
        val values = resources.getStringArray(R.array.default_route_values)
        val index = values.indexOf(profile.defaultRoute ?: DataStore.defaultRoute).coerceAtLeast(0)
        defaultRouteValue.text = entries[index]
    }

    private fun showDefaultRouteDialog() {
        val profile = RouteProfiles.active()
        val current = profile.defaultRoute ?: DataStore.defaultRoute
        val entries = resources.getStringArray(R.array.default_route_entries)
        val values = resources.getStringArray(R.array.default_route_values)
        val checkedItem = values.indexOf(current).coerceAtLeast(0)
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.default_route)
            .setSingleChoiceItems(entries, checkedItem) { dialog, which ->
                val value = values[which]
                if (current != value) {
                    if (profile.id == RouteProfile.DEFAULT_ID) {
                        DataStore.defaultRoute = value
                    }
                    RouteProfiles.update(profile.copy(defaultRoute = value))
                    updateDefaultRouteValue()
                    needReload()
                }
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseProfile() {
        runOnLifecycleDispatcher {
            val profiles = RouteProfiles.all()
            val active = RouteProfiles.active().id
            onMainDispatcher {
                if (view == null) return@onMainDispatcher
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.route_profiles_title)
                    .setSingleChoiceItems(profiles.map { it.displayName() }.toTypedArray(), profiles.indexOfFirst { it.id == active }) { dialog, index ->
                        dialog.dismiss()
                        selectProfile(profiles[index].id)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun selectProfile(id: Long) {
        if (RouteProfiles.active().id == id) return
        undoManager.flush()
        DataStore.activeRouteProfile = id
        refreshActiveProfile()
    }

    private fun refreshActiveProfile() {
        updateDefaultRouteValue()
        ruleAdapter.ruleList.clear()
        ruleAdapter.notifyDataSetChanged()
        runOnLifecycleDispatcher { ruleAdapter.reload() }
        needReload()
    }

    private fun editProfile(profile: RouteProfile? = null, duplicate: Boolean = false) {
        val context = requireContext()
        val fields = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = dp2px(24)
            setPadding(padding, 0, padding, 0)
        }
        val name = EditText(context).apply {
            setSingleLine()
            setHint(R.string.profile_name)
            if (duplicate) setText(getString(R.string.route_copy_profile_name, profile?.displayName()))
            else setText(profile?.name)
        }
        val remoteDns = EditText(context).apply {
            setSingleLine()
            setHint(R.string.remote_dns)
            setText(profile?.remoteDns)
        }
        val directDns = EditText(context).apply {
            setSingleLine()
            setHint(R.string.direct_dns)
            setText(profile?.directDns)
        }
        fields.addView(name)
        fields.addView(remoteDns)
        fields.addView(directDns)
        val automatic = Switch(context).apply {
            setText(R.string.route_auto_update)
            isChecked = profile?.autoUpdate == true
        }
        if (profile?.sourceUrl != null && !duplicate) fields.addView(automatic)

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(if (profile == null || duplicate) R.string.route_add_profile else R.string.route_edit_profile)
            .setView(fields)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
        dialog.getButton(android.app.Dialog.BUTTON_POSITIVE).setOnClickListener {
            val title = name.text.toString().trim()
            if (title.isEmpty() && (duplicate || profile?.id != RouteProfile.DEFAULT_ID)) {
                name.error = getString(R.string.route_profile_name_required)
                return@setOnClickListener
            }
            val remote = remoteDns.text.toString().trim().ifEmpty { null }
            val direct = directDns.text.toString().trim().ifEmpty { null }
            if (profile == null || duplicate) {
                dialog.dismiss()
                runOnLifecycleDispatcher {
                    val id = RouteProfiles.create(
                        RouteProfile(
                            name = title,
                            defaultRoute = profile?.defaultRoute ?: DataStore.defaultRoute,
                            remoteDns = remote,
                            directDns = direct,
                        ),
                        copyFrom = profile?.id,
                    )
                    onMainDispatcher { if (view != null) selectProfile(id) }
                }
            } else {
                val changed = profile.copy(name = title, remoteDns = remote, directDns = direct, autoUpdate = automatic.isChecked)
                RouteProfiles.update(changed)
                if (changed.autoUpdate) RouteProfileUpdater.schedule()
                updateDefaultRouteValue()
                needReload()
                dialog.dismiss()
            }
        }
    }

    private fun deleteProfile(profile: RouteProfile) {
        if (profile.id == RouteProfile.DEFAULT_ID) {
            snackbar(getString(R.string.route_cannot_delete_default)).show()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.route_delete_profile)
            .setMessage(profile.displayName())
            .setPositiveButton(R.string.yes) { _, _ ->
                undoManager.flush()
                runOnLifecycleDispatcher {
                    RouteProfiles.delete(profile)
                    onMainDispatcher { if (view != null) refreshActiveProfile() }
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
                val value = input.text.toString()
                loadDocument {
                    if (remote) RouteProfileDocument.download(value.trim()) else RouteProfileDocument.decode(value)
                }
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
                    val id = RouteProfiles.importProfile(profile.copy(autoUpdate = autoUpdate), document.rules)
                    if (autoUpdate) RouteProfileUpdater.schedule()
                    onMainDispatcher { if (view != null) selectProfile(id) }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshRemoteProfiles() {
        runOnLifecycleDispatcher {
            val profiles = RouteProfiles.all().filter { it.sourceUrl != null }
            var updated = 0
            val failures = mutableListOf<String>()
            for (profile in profiles) {
                try {
                    val document = onIoDispatcher { RouteProfileDocument.download(checkNotNull(profile.sourceUrl)) }
                    RouteProfiles.importProfile(document.profile, document.rules, replaceId = profile.id)
                    updated++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures.add("${profile.displayName()}: ${e.readableMessage}")
                }
            }
            onMainDispatcher {
                if (view == null) return@onMainDispatcher
                if (updated != 0) refreshActiveProfile()
                if (failures.isEmpty()) {
                    snackbar(getString(R.string.route_remote_updated, updated)).show()
                } else {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(getString(R.string.route_remote_updated, updated))
                        .setMessage(failures.joinToString("\n"))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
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
                        if (view == null) return@onMainDispatcher
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(country.replace('_', ' '))
                            .setItems(entries.map { it.name }.toTypedArray()) { _, index ->
                                loadDocument { RouteProfileDocument.download(entries[index].url) }
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMainDispatcher { if (view != null) snackbar(e.readableMessage).show() }
            }
        }
    }

    private fun shareProfile() {
        val profile = RouteProfiles.active()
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
        val service = activity.connection.service.takeIf { DataStore.serviceState.connected }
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
        if (::ruleAdapter.isInitialized) {
            undoManager.flush()
            ProfileManager.removeListener(ruleAdapter)
        }
        super.onDestroyView()
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_new_route -> {
                startActivity(Intent(context, RouteSettingsActivity::class.java).apply {
                    putExtra(RouteSettingsActivity.EXTRA_ROUTE_PROFILE_ID, RouteProfiles.active().id)
                })
            }
            R.id.action_new_route_profile -> editProfile()
            R.id.action_edit_route_profile -> editProfile(RouteProfiles.active())
            R.id.action_copy_route_profile -> editProfile(RouteProfiles.active(), duplicate = true)
            R.id.action_delete_route_profile -> deleteProfile(RouteProfiles.active())
            R.id.action_import_route_profile -> showImportDialog(remote = false)
            R.id.action_import_remote_route_profile -> showImportDialog(remote = true)
            R.id.action_refresh_remote_route_profiles -> refreshRemoteProfiles()
            R.id.action_browse_route_catalog -> browseRouteCatalog()
            R.id.action_share_route_profile -> shareProfile()
            R.id.action_test_route_profile -> showRouteTester()
            R.id.action_scan_route_profile -> scanRoute.launch(Intent(requireContext(), ScannerActivity::class.java).apply {
                putExtra(ScannerActivity.EXTRA_RETURN_TEXT, true)
            })
            R.id.action_reset_route -> {
                val profile = RouteProfiles.active()
                MaterialAlertDialogBuilder(activity).setTitle(R.string.route_reset)
                    .setMessage(profile.displayName())
                    .setPositiveButton(R.string.yes) { _, _ ->
                        undoManager.flush()
                        runOnLifecycleDispatcher {
                            SagerDatabase.rulesDao.deleteProfileRules(profile.id)
                            if (profile.id == RouteProfile.DEFAULT_ID) DataStore.rulesFirstCreate = false
                            ruleAdapter.reload()
                            onMainDispatcher { if (view != null) needReload() }
                        }
                    }
                    .setNegativeButton(R.string.no, null)
                    .show()
            }
            R.id.action_manage_assets -> {
                startActivity(Intent(requireContext(), AssetsActivity::class.java))
            }
        }
        return true
    }

    inner class RuleAdapter : RecyclerView.Adapter<RuleAdapter.RuleHolder>(), ProfileManager.RuleListener, UndoSnackbarManager.Interface<RuleEntity> {

        val ruleList = ArrayList<RuleEntity>()
        suspend fun reload() {
            val id = RouteProfiles.active().id
            val rules = ProfileManager.getRules()
            onMainDispatcher {
                if (view == null || RouteProfiles.active().id != id) return@onMainDispatcher
                ruleList.clear()
                ruleList.addAll(rules)
                notifyDataSetChanged()
            }
        }

        init {
            runOnDefaultDispatcher {
                reload()
            }
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ) = RuleHolder(LayoutRouteItemBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: RuleHolder, position: Int) {
            holder.bind(ruleList[position])
        }

        override fun getItemCount() = ruleList.size

        override fun getItemId(position: Int) = ruleList[position].id

        private val updated = LinkedHashMap<Long, RuleEntity>()
        fun move(from: Int, to: Int) {
            val first = ruleList[from]
            var previousOrder = first.userOrder
            val (step, range) = if (from < to) Pair(1, from until to) else Pair(-1, from downTo to + 1)
            for (i in range) {
                val next = ruleList[i + step]
                val order = next.userOrder
                next.userOrder = previousOrder
                previousOrder = order
                ruleList[i] = next
                updated[next.id] = next
            }
            first.userOrder = previousOrder
            ruleList[to] = first
            updated[first.id] = first
            notifyItemMoved(from, to)
        }

        fun commitMove() {
            if (updated.isEmpty()) return
            val orders = updated.mapValues { it.value.userOrder }
            updated.clear()
            runOnDefaultDispatcher {
                SagerDatabase.instance.runInTransaction {
                    for ((id, order) in orders) SagerDatabase.rulesDao.updateOrder(id, order)
                }
                onMainDispatcher { if (view != null) needReload() }
            }
        }

        fun remove(index: Int) {
            ruleList.removeAt(index)
            notifyItemRemoved(index)
        }

        override fun undo(actions: List<Pair<Int, RuleEntity>>) {
            for ((index, item) in actions) {
                ruleList.add(index, item)
                notifyItemInserted(index)
            }
        }

        override fun commit(actions: List<Pair<Int, RuleEntity>>) {
            val rules = actions.map { it.second }
            runOnDefaultDispatcher {
                ProfileManager.deleteRules(rules)
            }
        }

        override suspend fun onAdd(rule: RuleEntity) {
            ruleListView.post {
                if (rule.routeProfileId != RouteProfiles.active().id || ruleList.any { it.id == rule.id }) return@post
                ruleList.add(rule)
                ruleAdapter.notifyItemInserted(ruleList.lastIndex)
                needReload()
            }
        }

        override suspend fun onUpdated(rule: RuleEntity) {
            ruleListView.post {
                val index = ruleList.indexOfFirst { it.id == rule.id }
                if (index == -1) return@post
                ruleList[index] = rule
                ruleAdapter.notifyItemChanged(index)
                needReload()
            }
        }

        override suspend fun onRemoved(ruleId: Long) {
            ruleListView.post {
                val index = ruleList.indexOfFirst { it.id == ruleId }
                if (index != -1) {
                    ruleList.removeAt(index)
                    ruleAdapter.notifyItemRemoved(index)
                }
                needReload()
            }
        }

        override suspend fun onCleared() {
            ruleListView.post {
                ruleList.clear()
                ruleAdapter.notifyDataSetChanged()
                needReload()
            }
        }

        inner class RuleHolder(binding: LayoutRouteItemBinding) : RecyclerView.ViewHolder(binding.root) {

            lateinit var rule: RuleEntity
            val profileName = binding.profileName
            val profileType = binding.profileType
            val routeOutbound = binding.routeOutbound
            val editButton = binding.edit
            val shareLayout = binding.share
            val enableSwitch = binding.enable

            fun bind(ruleEntity: RuleEntity) {
                rule = ruleEntity
                profileName.text = rule.displayName()
                profileType.text = rule.mkSummary()
                routeOutbound.text = rule.displayOutbound()
                itemView.setOnClickListener {
                    enableSwitch.performClick()
                }
                enableSwitch.setOnCheckedChangeListener(null)
                enableSwitch.isChecked = rule.enabled
                enableSwitch.setOnCheckedChangeListener { _, isChecked ->
                    val updatedRule = rule.copy(enabled = isChecked)
                    rule = updatedRule
                    val index = bindingAdapterPosition
                    if (index != RecyclerView.NO_POSITION) ruleList[index] = updatedRule
                    runOnDefaultDispatcher {
                        SagerDatabase.rulesDao.updateEnabled(updatedRule.id, isChecked)
                        onMainDispatcher { if (view != null) needReload() }
                    }
                }
                editButton.setOnClickListener {
                    startActivity(Intent(it.context, RouteSettingsActivity::class.java).apply {
                        putExtra(RouteSettingsActivity.EXTRA_ROUTE_ID, rule.id)
                    })
                }
            }
        }

    }

}
