package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.RouteProfileUpdater
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.RouteProfile
import io.nekohasekai.sagernet.database.RouteProfiles
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutRouteItemBinding
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import kotlinx.coroutines.launch

/** Edits the profile opened from a route card, whether or not that profile is active. */
class RouteProfileActivity : ThemedActivity(R.layout.layout_route_profile_rules) {
    companion object {
        const val EXTRA_PROFILE_ID = "routeProfileId"
        private const val STATE_CHANGED = "changed"
    }

    private val profileId by lazy { intent.getLongExtra(EXTRA_PROFILE_ID, 0) }
    private val rulesDao get() = SagerDatabase.rulesDao
    private var profile: RouteProfile? = null
    private var changed = false
    private lateinit var undoManager: UndoSnackbarManager<RuleEntity>
    private val adapter = RuleAdapter()
    private val ruleEditor = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) markChanged()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (profileId == 0L) {
            finish()
            return
        }
        if (savedInstanceState?.getBoolean(STATE_CHANGED) == true) markChanged()
        onBackPressedDispatcher.addCallback(this) { finish() }

        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.route_edit_profile)
            setDisplayHomeAsUpEnabled(true)
        }

        val settings = findViewById<View>(R.id.route_profile_settings)
        val defaultRoute = findViewById<View>(R.id.default_route_button)
        settings.isEnabled = false
        defaultRoute.isEnabled = false
        settings.setOnClickListener { profile?.let(::showSettings) }
        defaultRoute.setOnClickListener { profile?.let(::chooseDefaultRoute) }

        val list = findViewById<RecyclerView>(R.id.route_list)
        ViewCompat.setAccessibilityHeading(findViewById(R.id.route_rules_title), true)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.coordinator), ListListener)
        list.layoutManager = FixedLinearLayoutManager(list)
        list.adapter = adapter
        undoManager = UndoSnackbarManager(this, adapter)
        ItemTouchHelper(RuleTouchCallback()).attachToRecyclerView(list)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    RouteProfiles.observe(profileId).collect { current ->
                        if (current == null) {
                            finish()
                            return@collect
                        }
                        val firstLoad = profile == null
                        profile = current
                        supportActionBar?.title = current.displayName()
                        settings.isEnabled = true
                        defaultRoute.isEnabled = true
                        findViewById<TextView>(R.id.default_route_value).text =
                            resources.getStringArray(R.array.default_route_entries)[defaultRouteIndex(current)]
                        if (firstLoad) invalidateOptionsMenu()
                    }
                }
                launch {
                    rulesDao.observeRules(profileId).collect(adapter::showRules)
                }
            }
        }
    }

    private fun defaultRouteIndex(profile: RouteProfile): Int =
        resources.getStringArray(R.array.default_route_values)
            .indexOf(profile.defaultRoute ?: DataStore.defaultRoute).coerceAtLeast(0)

    private fun chooseDefaultRoute(profile: RouteProfile) {
        val index = defaultRouteIndex(profile)
        val values = resources.getStringArray(R.array.default_route_values)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.default_route)
            .setSingleChoiceItems(R.array.default_route_entries, index) { dialog, selected ->
                if (selected != index) {
                    RouteProfiles.updateDefaultRoute(profile.id, values[selected])
                    markChanged()
                }
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSettings(profile: RouteProfile) {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = dp2px(24)
            setPadding(padding, 0, padding, 0)
        }
        fun field(hint: Int, value: String?) = EditText(this).apply {
            setSingleLine()
            setHint(hint)
            setText(value)
            fields.addView(this)
        }
        val name = field(R.string.profile_name, profile.name)
        val remote = field(R.string.remote_dns, profile.remoteDns)
        val direct = field(R.string.direct_dns, profile.directDns)
        val automatic = Switch(this).apply {
            setText(R.string.route_auto_update)
            isChecked = profile.autoUpdate
        }
        if (profile.sourceUrl != null) fields.addView(automatic)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.route_profile_settings)
            .setView(fields)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(android.app.Dialog.BUTTON_POSITIVE).setOnClickListener {
            val title = name.text.toString().trim()
            if (title.isEmpty() && profile.id != RouteProfile.DEFAULT_ID) {
                name.error = getString(R.string.route_profile_name_required)
                return@setOnClickListener
            }
            val updated = profile.copy(
                name = title,
                remoteDns = remote.text.toString().trim().ifEmpty { null },
                directDns = direct.text.toString().trim().ifEmpty { null },
                autoUpdate = automatic.isChecked,
            )
            if (updated != profile) {
                RouteProfiles.updateSettings(updated)
                if (updated.autoUpdate) RouteProfileUpdater.schedule()
                if (updated.remoteDns != profile.remoteDns || updated.directDns != profile.directDns) markChanged()
            }
            dialog.dismiss()
        }
    }

    private fun showResetDialog(profile: RouteProfile) {
        MaterialAlertDialogBuilder(this).setTitle(R.string.route_reset)
            .setMessage(profile.displayName())
            .setPositiveButton(R.string.yes) { _, _ ->
                undoManager.flush()
                adapter.flushRemovals()
                rulesDao.deleteProfileRules(profile.id)
                if (profile.id == RouteProfile.DEFAULT_ID) {
                    DataStore.rulesFirstCreate = false
                    runOnDefaultDispatcher { ProfileManager.getRules() }
                }
                markChanged()
            }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    private fun editRule(ruleId: Long = 0) {
        ruleEditor.launch(Intent(this, RouteSettingsActivity::class.java)
            .putExtra(RouteSettingsActivity.EXTRA_ROUTE_PROFILE_ID, profileId)
            .putExtra(RouteSettingsActivity.EXTRA_ROUTE_ID, ruleId))
    }

    private fun markChanged() {
        changed = true
        setResult(RESULT_OK, Intent().putExtra(EXTRA_PROFILE_ID, profileId))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        flushRuleChanges()
        outState.putBoolean(STATE_CHANGED, changed)
        super.onSaveInstanceState(outState)
    }

    override fun finish() {
        flushRuleChanges()
        super.finish()
    }

    private fun flushRuleChanges() {
        if (::undoManager.isInitialized) {
            undoManager.flush()
            adapter.flushRemovals()
            adapter.finishDrag()
        }
    }

    override fun snackbarInternal(text: CharSequence): Snackbar =
        Snackbar.make(findViewById(R.id.coordinator), text, Snackbar.LENGTH_LONG)

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.route_profile_rules_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_new_route).isEnabled = profile != null
        menu.findItem(R.id.action_reset_route).isEnabled = profile != null
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_new_route -> {
            editRule()
            true
        }
        R.id.action_reset_route -> {
            profile?.let(::showResetDialog)
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private inner class RuleTouchCallback : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START
    ) {
        private var draggedHolder: RecyclerView.ViewHolder? = null

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                draggedHolder = viewHolder
                adapter.startDrag()
            }
        }

        override fun onMove(list: RecyclerView, holder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val from = holder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
            adapter.move(from, to)
            return true
        }

        override fun clearView(list: RecyclerView, holder: RecyclerView.ViewHolder) {
            super.clearView(list, holder)
            if (holder === draggedHolder) {
                draggedHolder = null
                adapter.finishDrag()
            }
        }

        override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {
            val index = holder.bindingAdapterPosition
            if (index != RecyclerView.NO_POSITION) undoManager.remove(index to adapter.remove(index))
        }
    }

    private inner class RuleAdapter : RecyclerView.Adapter<RuleHolder>(), UndoSnackbarManager.Interface<RuleEntity> {
        private var rules = mutableListOf<RuleEntity>()
        private val pendingRemovals = LinkedHashMap<Long, RuleEntity>()
        private var originalOrders: Map<Long, Long>? = null

        init {
            setHasStableIds(true)
        }

        fun showRules(saved: List<RuleEntity>) {
            if (originalOrders != null) return
            val visible = saved.filterNot { it.id in pendingRemovals }
            if (rules != visible) {
                rules = visible.toMutableList()
                notifyDataSetChanged()
            }
            showCount()
        }

        private fun showCount() {
            findViewById<TextView>(R.id.route_rules_title).text =
                resources.getQuantityString(R.plurals.route_rule_count, rules.size, rules.size)
            findViewById<View>(R.id.route_rules_empty).isVisible = rules.isEmpty()
        }

        fun startDrag() {
            originalOrders = rules.associate { it.id to it.userOrder }
        }

        fun move(from: Int, to: Int) {
            rules.add(to, rules.removeAt(from))
            notifyItemMoved(from, to)
        }

        fun finishDrag() {
            val original = originalOrders ?: return
            originalOrders = null
            val sortedOrders = rules.map { original.getValue(it.id) }.sorted()
            val reordered = rules.mapIndexed { index, rule -> rule.id to sortedOrders[index] }
                .filter { (id, order) -> original[id] != order }
            if (reordered.isNotEmpty()) {
                SagerDatabase.instance.runInTransaction {
                    for ((id, order) in reordered) rulesDao.updateOrder(id, order)
                }
                markChanged()
            }
            findViewById<RecyclerView>(R.id.route_list).post {
                if (!isFinishing) showRules(rulesDao.rulesForProfile(profileId))
            }
        }

        fun remove(index: Int): RuleEntity {
            val removed = rules.removeAt(index)
            pendingRemovals[removed.id] = removed
            notifyItemRemoved(index)
            showCount()
            return removed
        }

        override fun undo(actions: List<Pair<Int, RuleEntity>>) {
            actions.forEach { pendingRemovals.remove(it.second.id) }
            showRules(rulesDao.rulesForProfile(profileId))
        }

        override fun commit(actions: List<Pair<Int, RuleEntity>>) = flushRemovals()

        fun flushRemovals() {
            if (pendingRemovals.isEmpty()) return
            rulesDao.deleteRules(pendingRemovals.values.toList())
            pendingRemovals.clear()
            markChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RuleHolder(LayoutRouteItemBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: RuleHolder, position: Int) = holder.bind(rules[position])
        override fun getItemCount() = rules.size
        override fun getItemId(position: Int) = rules[position].id
    }

    private inner class RuleHolder(private val binding: LayoutRouteItemBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(rule: RuleEntity) {
            binding.profileName.text = rule.displayName()
            binding.profileType.text = rule.mkSummary()
            binding.routeOutbound.text = rule.displayOutbound()
            // Same rule-row behavior as Throne: tap to edit, use the switch to enable or disable.
            itemView.setOnClickListener { editRule(rule.id) }
            binding.edit.setOnClickListener { editRule(rule.id) }
            binding.enable.setOnCheckedChangeListener(null)
            binding.enable.isChecked = rule.enabled
            binding.enable.setOnCheckedChangeListener { _, enabled ->
                rulesDao.updateEnabled(rule.id, enabled)
                markChanged()
            }
        }
    }
}
