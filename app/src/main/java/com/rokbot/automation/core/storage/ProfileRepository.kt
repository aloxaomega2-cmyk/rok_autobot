package com.rokbot.automation.core.storage

import android.content.Context
import android.content.SharedPreferences
import com.rokbot.automation.core.model.*

class ProfileRepository(context: Context) {

    private val globalPrefs: SharedPreferences =
        context.getSharedPreferences("rok_global_settings", Context.MODE_PRIVATE)

    private val accountPrefsMap: Map<AccountId, SharedPreferences> = AccountId.entries.associateWith { id ->
        context.getSharedPreferences(id.prefName, Context.MODE_PRIVATE)
    }

    fun loadGlobalSettings(): GlobalBotSettings {
        val activeAcc = runCatching {
            AccountId.valueOf(globalPrefs.getString("active_account", AccountId.ACCOUNT_1.name)!!)
        }.getOrDefault(AccountId.ACCOUNT_1)

        val mode = runCatching {
            SessionMode.valueOf(globalPrefs.getString("session_mode", SessionMode.LONG_24_7.name)!!)
        }.getOrDefault(SessionMode.LONG_24_7)

        return GlobalBotSettings(
            activeAccount = activeAcc,
            sessionMode = mode,
            multiAccountEnabled = globalPrefs.getBoolean("multi_account", false),
            accountRotationMinutes = globalPrefs.getInt("rotation_min", 60),
            maxTempCelsius = globalPrefs.getFloat("max_temp_c", 41.0f),
            resumeTempCelsius = globalPrefs.getFloat("resume_temp_c", 37.5f),
            cyclePauseSec = globalPrefs.getInt("cycle_pause_sec", 15),
            rokPackageName = globalPrefs.getString("rok_pkg", "com.lilithgame.roc.gp") ?: "com.lilithgame.roc.gp"
        )
    }

    fun saveGlobalSettings(settings: GlobalBotSettings) {
        globalPrefs.edit()
            .putString("active_account", settings.activeAccount.name)
            .putString("session_mode", settings.sessionMode.name)
            .putBoolean("multi_account", settings.multiAccountEnabled)
            .putInt("rotation_min", settings.accountRotationMinutes)
            .putFloat("max_temp_c", settings.maxTempCelsius)
            .putFloat("resume_temp_c", settings.resumeTempCelsius)
            .putInt("cycle_pause_sec", settings.cyclePauseSec)
            .putString("rok_pkg", settings.rokPackageName)
            .apply()
    }

    fun loadAccountConfig(accountId: AccountId): AccountConfig {
        val prefs = accountPrefsMap.getValue(accountId)
        val default = AccountConfig(accountId)

        val enabledSet = prefs.getStringSet("enabled_modules", null)
            ?.mapNotNull { runCatching { ModuleType.valueOf(it) }.getOrNull() }
            ?.toSet() ?: default.enabledModules

        val resOrder = prefs.getString("res_priority", null)
            ?.split(",")
            ?.mapNotNull { runCatching { ResourceType.valueOf(it) }.getOrNull() }
            ?.takeIf { it.isNotEmpty() } ?: default.resourcePriority

        val branch = runCatching {
            AcademyBranch.valueOf(prefs.getString("academy_branch", default.academyBranch.name)!!)
        }.getOrDefault(default.academyBranch)

        val intervals = ModuleType.entries.associateWith { module ->
            prefs.getLong("interval_${module.name}", module.defaultIntervalSec)
        }

        val scanSequence = prefs.getString("gem_scan_sequence", null)
            ?.split("|")
            ?.mapNotNull { token ->
                val parts = token.split(":")
                val direction = parts.firstOrNull()?.let {
                    runCatching { GemSwipeDirection.valueOf(it) }.getOrNull()
                } ?: return@mapNotNull null
                val count = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 10) ?: 1
                GemScanStep(direction, count)
            }
            ?.take(8)
            ?.takeIf { it.isNotEmpty() }
            ?: default.gemScanSequence

        return AccountConfig(
            accountId = accountId,
            enabledModules = enabledSet,
            resourcePriority = resOrder,
            targetTileLevel = prefs.getInt("tile_level", default.targetTileLevel),
            totalMarchSlots = prefs.getInt("total_march_slots", default.totalMarchSlots).coerceIn(1, 7),
            maxGemGatherMarches = prefs.getInt("max_gem_gather_marches", default.maxGemGatherMarches)
                .coerceIn(1, prefs.getInt("total_march_slots", default.totalMarchSlots).coerceIn(1, 7)),
            enableGemDispatch = prefs.getBoolean("enable_gem_dispatch", default.enableGemDispatch),
            gemScanSequence = scanSequence,
            gemScanPauseMs = prefs.getLong("gem_scan_pause_ms", default.gemScanPauseMs).coerceIn(700L, 8000L),
            academyBranch = branch,
            moduleIntervalsSec = intervals
        )
    }

    fun saveAccountConfig(config: AccountConfig) {
        val editor = accountPrefsMap.getValue(config.accountId).edit()
            .putStringSet("enabled_modules", config.enabledModules.map { it.name }.toSet())
            .putString("res_priority", config.resourcePriority.joinToString(",") { it.name })
            .putInt("tile_level", config.targetTileLevel)
            .putInt("total_march_slots", config.totalMarchSlots.coerceIn(1, 7))
            .putInt(
                "max_gem_gather_marches",
                config.maxGemGatherMarches.coerceIn(1, config.totalMarchSlots.coerceIn(1, 7))
            )
            .putBoolean("enable_gem_dispatch", config.enableGemDispatch)
            .putString(
                "gem_scan_sequence",
                config.gemScanSequence.take(8).joinToString("|") { "${it.direction.name}:${it.count.coerceIn(1, 10)}" }
            )
            .putLong("gem_scan_pause_ms", config.gemScanPauseMs.coerceIn(700L, 8000L))
            .putString("academy_branch", config.academyBranch.name)
        config.moduleIntervalsSec.forEach { (module, sec) ->
            editor.putLong("interval_${module.name}", sec)
        }
        editor.apply()
    }

    fun saveNextModuleTimestamp(accountId: AccountId, module: ModuleType, nextElapsedMs: Long) {
        accountPrefsMap.getValue(accountId).edit()
            .putLong("next_run_${module.name}", nextElapsedMs)
            .apply()
    }

    fun getNextModuleTimestamp(accountId: AccountId, module: ModuleType): Long {
        return accountPrefsMap.getValue(accountId).getLong("next_run_${module.name}", 0L)
    }
}
