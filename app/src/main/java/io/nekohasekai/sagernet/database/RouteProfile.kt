package io.nekohasekai.sagernet.database

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.withTransaction
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.app
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName = "route_profiles")
data class RouteProfile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val defaultRoute: String? = null,
    val remoteDns: String? = null,
    val directDns: String? = null,
    val sourceUrl: String? = null,
    @ColumnInfo(defaultValue = "0")
    val autoUpdate: Boolean = false,
) {
    fun displayName() = name.ifBlank { app.getString(R.string.route_default_profile) }

    @Dao
    interface Store {
        @Query("SELECT * FROM route_profiles ORDER BY id")
        fun all(): List<RouteProfile>

        @Query("SELECT * FROM route_profiles WHERE id = :id")
        fun get(id: Long): RouteProfile?

        @Query("INSERT OR IGNORE INTO route_profiles (id, name) VALUES (1, '')")
        fun ensureDefault()

        @Insert
        fun insert(profile: RouteProfile): Long

        @Update
        fun update(profile: RouteProfile)

        @Query("DELETE FROM route_profiles WHERE id = :id")
        fun delete(id: Long)

        @Query("DELETE FROM route_profiles")
        fun reset()
    }

    companion object {
        const val DEFAULT_ID = 1L
        const val ACTIVE_KEY = "activeRouteProfile"
    }
}

object RouteProfiles {
    private val store get() = SagerDatabase.instance.routeProfiles()

    data class Snapshot(val profile: RouteProfile, val rules: List<RuleEntity>)

    fun all(): List<RouteProfile> {
        store.ensureDefault()
        return store.all()
    }

    fun active(): RouteProfile =
        store.get(DataStore.activeRouteProfile) ?: store.get(RouteProfile.DEFAULT_ID)
            ?: RouteProfile(id = RouteProfile.DEFAULT_ID, name = "")

    fun snapshot(): Snapshot = SagerDatabase.instance.runInTransaction<Snapshot> {
        val profile = active()
        Snapshot(profile, SagerDatabase.rulesDao.enabledRules(profile.id))
    }

    suspend fun create(profile: RouteProfile, copyFrom: Long? = null): Long = SagerDatabase.instance.withTransaction {
        store.ensureDefault()
        val id = store.insert(profile.copy(id = 0))
        if (copyFrom != null) {
            SagerDatabase.rulesDao.insert(SagerDatabase.rulesDao.rulesForProfile(copyFrom).map {
                it.copy(id = 0, routeProfileId = id)
            })
        }
        id
    }

    suspend fun importProfile(
        profile: RouteProfile,
        rules: List<RuleEntity>,
        replaceId: Long? = null,
        automatic: Boolean = false,
    ): Long =
        SagerDatabase.instance.withTransaction {
            store.ensureDefault()
            val id = if (replaceId == null) {
                store.insert(profile.copy(id = 0))
            } else {
                val current = store.get(replaceId) ?: return@withTransaction replaceId
                check(current.sourceUrl != null && current.sourceUrl == profile.sourceUrl)
                if (automatic && !current.autoUpdate) return@withTransaction replaceId
                store.update(profile.copy(id = replaceId, name = current.name, autoUpdate = current.autoUpdate))
                SagerDatabase.rulesDao.deleteProfileRules(replaceId)
                replaceId
            }
            SagerDatabase.rulesDao.insert(rules.mapIndexed { index, rule ->
                rule.copy(id = 0, routeProfileId = id, userOrder = index + 1L)
            })
            id
        }

    fun update(profile: RouteProfile) {
        store.ensureDefault()
        store.update(profile)
    }

    suspend fun delete(profile: RouteProfile) {
        require(profile.id != RouteProfile.DEFAULT_ID)
        SagerDatabase.instance.withTransaction {
            SagerDatabase.rulesDao.deleteProfileRules(profile.id)
            store.delete(profile.id)
        }
        if (DataStore.activeRouteProfile == profile.id) {
            DataStore.activeRouteProfile = RouteProfile.DEFAULT_ID
        }
    }

    fun backup() = JSONObject().apply {
        put("active", active().id)
        put("profiles", JSONArray().apply {
            for (profile in all()) put(profile.toJson().put("id", profile.id))
        })
        put("ruleProfiles", JSONObject().apply {
            for (rule in SagerDatabase.rulesDao.allRules()) {
                if (rule.routeProfileId != RouteProfile.DEFAULT_ID) {
                    put(rule.id.toString(), rule.routeProfileId)
                }
            }
        })
    }

    fun restore(options: JSONObject?, rules: List<RuleEntity>) {
        val entries = options?.getJSONArray("profiles") ?: JSONArray()
        val profiles = (0 until entries.length()).map {
            val entry = entries.getJSONObject(it)
            profileFromJson(entry).copy(id = entry.getLong("id"))
        }
        val profileIds = profiles.map { it.id }.toSet()
        require(profileIds.size == profiles.size && profileIds.all { it > 0 })
        val assignments = options?.optJSONObject("ruleProfiles")
        val restoredRules = rules.map { rule ->
            val id = assignments?.optLong(rule.id.toString())?.takeIf(profileIds::contains)
            rule.copy(routeProfileId = id ?: RouteProfile.DEFAULT_ID)
        }
        SagerDatabase.instance.runInTransaction {
            SagerDatabase.rulesDao.reset()
            store.reset()
            profiles.forEach { store.insert(it) }
            store.ensureDefault()
            SagerDatabase.rulesDao.insert(restoredRules)
        }
        DataStore.activeRouteProfile = options?.optLong("active")?.takeIf(profileIds::contains) ?: RouteProfile.DEFAULT_ID
    }

    internal fun RouteProfile.toJson() = JSONObject().apply {
        put("name", name)
        put("defaultRoute", defaultRoute)
        put("remoteDns", remoteDns)
        put("directDns", directDns)
        put("sourceUrl", sourceUrl)
        if (autoUpdate) put("autoUpdate", true)
    }

    internal fun profileFromJson(json: JSONObject): RouteProfile {
        fun optional(key: String) = if (json.isNull(key)) null else json.getString(key)
        val defaultRoute = optional("defaultRoute")
        require(defaultRoute == null || defaultRoute in setOf("proxy", "direct"))
        return RouteProfile(
            name = json.getString("name"),
            defaultRoute = defaultRoute,
            remoteDns = optional("remoteDns")?.takeIf(String::isNotBlank),
            directDns = optional("directDns")?.takeIf(String::isNotBlank),
            sourceUrl = optional("sourceUrl")?.takeIf(String::isNotBlank),
            autoUpdate = json.optBoolean("autoUpdate"),
        )
    }
}
