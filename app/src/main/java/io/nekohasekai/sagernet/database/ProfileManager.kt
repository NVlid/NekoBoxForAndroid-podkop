package io.nekohasekai.sagernet.database

import android.database.sqlite.SQLiteCantOpenDatabaseException
import androidx.room.withTransaction
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SrsRuleSets
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import java.io.IOException
import java.sql.SQLException
import java.util.*


object ProfileManager {

    interface Listener {
        suspend fun onAdd(profile: ProxyEntity)
        suspend fun onUpdated(data: TrafficData)
        suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean)
        suspend fun onRemoved(groupId: Long, profileId: Long)
    }

    interface RuleListener {
        suspend fun onAdd(rule: RuleEntity)
        suspend fun onUpdated(rule: RuleEntity)
        suspend fun onRemoved(ruleId: Long)
        suspend fun onCleared()
    }

    private val listeners = ArrayList<Listener>()
    private val ruleListeners = ArrayList<RuleListener>()

    suspend fun iterator(what: suspend Listener.() -> Unit) {
        synchronized(listeners) {
            listeners.toList()
        }.forEach { listener ->
            what(listener)
        }
    }

    suspend fun ruleIterator(what: suspend RuleListener.() -> Unit) {
        val ruleListeners = synchronized(ruleListeners) {
            ruleListeners.toList()
        }
        for (listener in ruleListeners) {
            what(listener)
        }
    }

    fun addListener(listener: Listener) {
        synchronized(listeners) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: Listener) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }

    fun addListener(listener: RuleListener) {
        synchronized(ruleListeners) {
            ruleListeners.add(listener)
        }
    }

    fun removeListener(listener: RuleListener) {
        synchronized(ruleListeners) {
            ruleListeners.remove(listener)
        }
    }

    suspend fun createProfile(groupId: Long, bean: AbstractBean): ProxyEntity {
        bean.applyDefaultValues()

        val profile = ProxyEntity(groupId = groupId).apply {
            id = 0
            putBean(bean)
            userOrder = SagerDatabase.proxyDao.nextOrder(groupId) ?: 1
        }
        profile.id = SagerDatabase.proxyDao.addProxy(profile)
        iterator { onAdd(profile) }
        return profile
    }

    suspend fun updateProfile(profile: ProxyEntity) {
        SagerDatabase.proxyDao.updateProxy(profile)
        iterator { onUpdated(profile, false) }
    }

    suspend fun updateProfile(profiles: List<ProxyEntity>) {
        SagerDatabase.proxyDao.updateProxy(profiles)
        profiles.forEach { postUpdate(it) }
    }

    suspend fun saveTestResults(results: Collection<ProxyEntity>): List<ProxyEntity> {
        if (results.isEmpty()) return emptyList()
        val saved = SagerDatabase.instance.withTransaction {
            val dao = SagerDatabase.proxyDao
            results.mapNotNull { result ->
                val current = dao.getById(result.id) ?: return@mapNotNull null
                if (current.groupId != result.groupId || current.type != result.type ||
                    current.requireBean() != result.requireBean()
                ) return@mapNotNull null

                dao.updateTestResult(result.id, result.ping, result.status, result.error)
                current.apply {
                    ping = result.ping
                    status = result.status
                    error = result.error
                }
            }
        }
        saved.forEach { postUpdate(it, noTraffic = true) }
        return saved
    }

    suspend fun deleteProfile2(groupId: Long, profileId: Long) {
        if (SagerDatabase.proxyDao.deleteById(profileId) == 0) return
        if (DataStore.selectedProxy == profileId) {
            DataStore.selectedProxy = 0L
        }
    }

    suspend fun deleteProfile(groupId: Long, profileId: Long) {
        if (SagerDatabase.proxyDao.deleteById(profileId) == 0) return
        if (DataStore.selectedProxy == profileId) {
            DataStore.selectedProxy = 0L
        }
        iterator { onRemoved(groupId, profileId) }
        if (SagerDatabase.proxyDao.countByGroup(groupId) > 1) {
            GroupManager.rearrange(groupId)
        }
    }

    fun getProfile(profileId: Long): ProxyEntity? {
        if (profileId == 0L) return null
        return try {
            SagerDatabase.proxyDao.getById(profileId)
        } catch (ex: SQLiteCantOpenDatabaseException) {
            throw IOException(ex)
        } catch (ex: SQLException) {
            Logs.w(ex)
            null
        }
    }

    fun getProfiles(profileIds: List<Long>): List<ProxyEntity> {
        if (profileIds.isEmpty()) return listOf()
        return try {
            SagerDatabase.proxyDao.getEntities(profileIds)
        } catch (ex: SQLiteCantOpenDatabaseException) {
            throw IOException(ex)
        } catch (ex: SQLException) {
            Logs.w(ex)
            listOf()
        }
    }

    // postUpdate: post to listeners, don't change the DB

    suspend fun postUpdate(profileId: Long, noTraffic: Boolean = false) {
        postUpdate(getProfile(profileId) ?: return, noTraffic)
    }

    suspend fun postUpdate(profile: ProxyEntity, noTraffic: Boolean = false) {
        iterator { onUpdated(profile, noTraffic) }
    }

    suspend fun postUpdate(data: TrafficData) {
        iterator { onUpdated(data) }
    }

    suspend fun createRule(rule: RuleEntity, post: Boolean = true): RuleEntity {
        SagerDatabase.instance.withTransaction {
            val dao = SagerDatabase.rulesDao
            rule.userOrder = dao.nextOrder(rule.routeProfileId) ?: 1
            rule.id = dao.createRule(rule)
        }
        if (post) {
            ruleIterator { onAdd(rule) }
        }
        return rule
    }

    suspend fun updateRule(rule: RuleEntity) {
        SagerDatabase.rulesDao.updateRule(rule)
        ruleIterator { onUpdated(rule) }
    }

    suspend fun deleteRule(ruleId: Long) {
        SagerDatabase.rulesDao.deleteById(ruleId)
        ruleIterator { onRemoved(ruleId) }
    }

    suspend fun deleteRules(rules: List<RuleEntity>) {
        SagerDatabase.rulesDao.deleteRules(rules)
        ruleIterator {
            rules.forEach {
                onRemoved(it.id)
            }
        }
    }

    suspend fun getRules(): List<RuleEntity> {
        val rules = SagerDatabase.rulesDao.rulesForProfile(RouteProfile.DEFAULT_ID)
        if (rules.isEmpty() && !DataStore.rulesFirstCreate) {
            DataStore.rulesFirstCreate = true
            createRule(
                RuleEntity(
                    name = app.getString(R.string.route_opt_block_quic),
                    port = "443",
                    network = "udp",
                    outbound = -2
                )
            )
            createRule(
                RuleEntity(
                    name = app.getString(R.string.route_opt_block_ads),
                    domains = SrsRuleSets.RU_ADS_GEOSITE,
                    outbound = -2
                )
            )
        }

        if (DataStore.routingDefaultsVersion < 1) {
            val legacyCountryRules = SagerDatabase.rulesDao.rulesForProfile(RouteProfile.DEFAULT_ID).filter {
                it.domains == "googleapis.cn" ||
                    (it.outbound == -1L && it.domains in setOf("geosite:cn", "geosite:ir", "geosite:ru")) ||
                    (it.outbound == -1L && it.ip in setOf("geoip:cn", "geoip:ir", "geoip:ru"))
            }
            if (legacyCountryRules.isNotEmpty()) deleteRules(legacyCountryRules)

            SagerDatabase.rulesDao.rulesForProfile(RouteProfile.DEFAULT_ID)
                .filter { it.domains == "geosite:category-ads-all" && it.outbound == -2L }
                .forEach {
                    it.domains = SrsRuleSets.RU_ADS_GEOSITE
                    updateRule(it)
                }

            val currentRules = SagerDatabase.rulesDao.rulesForProfile(RouteProfile.DEFAULT_ID)
            if (currentRules.none { it.domains == SrsRuleSets.RU_BLOCKED_GEOSITE }) {
                createRule(
                    RuleEntity(
                        name = app.getString(R.string.route_ru_blocked_domains),
                        domains = SrsRuleSets.RU_BLOCKED_GEOSITE,
                        outbound = 0,
                        enabled = true,
                    ), false
                )
            }
            if (currentRules.none { it.ip == SrsRuleSets.RU_BLOCKED_GEOIP }) {
                createRule(
                    RuleEntity(
                        name = app.getString(R.string.route_ru_blocked_ip),
                        ip = SrsRuleSets.RU_BLOCKED_GEOIP,
                        outbound = 0,
                        enabled = true,
                    ), false
                )
            }
            DataStore.routingDefaultsVersion = 1
        }
        return SagerDatabase.rulesDao.rulesForProfile(RouteProfiles.active().id)
    }

}
