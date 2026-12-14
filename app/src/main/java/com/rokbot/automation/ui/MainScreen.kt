package com.rokbot.automation.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.rokbot.automation.core.model.*
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    globalSettings: GlobalBotSettings,
    accountConfig: AccountConfig,
    status: BotStatusSnapshot,
    accessibilityReady: Boolean,
    overlayReady: Boolean,
    onGlobalChange: (GlobalBotSettings) -> Unit,
    onAccountConfigChange: (AccountConfig) -> Unit,
    onOpenPermissions: () -> Unit,
    onLaunchOverlayAndCapture: () -> Unit,
    onStopService: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("RoK Bot • HyperOS") },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                actions = {
                    AssistChip(
                        onClick = {},
                        label = { Text(String.format(Locale.US, "%.1f°C", status.batteryTempC)) },
                        leadingIcon = { Icon(Icons.Rounded.Thermostat, contentDescription = null) }
                    )
                }
            )
        },
        containerColor = Color.Black
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!accessibilityReady || !overlayReady) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF2B1215))) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = Color(0xFFFF5252))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Требуются разрешения", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Accessibility: ${if (accessibilityReady) "OK" else "Нет"} • Оверлей: ${if (overlayReady) "OK" else "Нет"}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            TextButton(onClick = onOpenPermissions) { Text("Настроить") }
                        }
                    }
                }
            }

            item {
                SectionCard("Профиль и режим сессии") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccountId.entries.forEach { acc ->
                            FilterChip(
                                selected = globalSettings.activeAccount == acc,
                                onClick = { onGlobalChange(globalSettings.copy(activeAccount = acc)) },
                                label = { Text(acc.displayName) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SessionMode.entries.forEach { mode ->
                            FilterChip(
                                selected = globalSettings.sessionMode == mode,
                                onClick = { onGlobalChange(globalSettings.copy(sessionMode = mode)) },
                                label = { Text(mode.title) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Мультиаккаунт (автосмена каждые ${globalSettings.accountRotationMinutes} мин)",
                            Modifier.weight(1f)
                        )
                        Switch(
                            checked = globalSettings.multiAccountEnabled,
                            onCheckedChange = { onGlobalChange(globalSettings.copy(multiAccountEnabled = it)) }
                        )
                    }
                }
            }

            item {
                SectionCard("Модули (${accountConfig.accountId.displayName})") {
                    ModuleType.entries.filter { it != ModuleType.SWITCH_ACCOUNT }.forEach { module ->
                        val enabled = module in accountConfig.enabledModules
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(module.title, style = MaterialTheme.typography.bodyMedium)
                                val sec = accountConfig.moduleIntervalsSec[module] ?: module.defaultIntervalSec
                                Text(
                                    "Интервал: ${sec / 60} мин",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.Gray
                                )
                            }
                            Switch(
                                checked = enabled,
                                onCheckedChange = { isChecked ->
                                    val next = if (isChecked) accountConfig.enabledModules + module
                                    else accountConfig.enabledModules - module
                                    onAccountConfigChange(accountConfig.copy(enabledModules = next))
                                }
                            )
                        }
                    }
                }
            }

            item {
                SectionCard("Фарм и Академия") {
                    Text(
                        "Главный ресурс: ${accountConfig.resourcePriority.first().ruLabel} (Ур. плитки: ${accountConfig.targetTileLevel})"
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(vertical = 6.dp)
                    ) {
                        ResourceType.entries.forEach { res ->
                            FilterChip(
                                selected = accountConfig.resourcePriority.firstOrNull() == res,
                                onClick = {
                                    val reordered = listOf(res) + ResourceType.entries.filter { it != res }
                                    onAccountConfigChange(accountConfig.copy(resourcePriority = reordered))
                                },
                                label = { Text(res.ruLabel) }
                            )
                        }
                    }
                    Slider(
                        value = accountConfig.targetTileLevel.toFloat(),
                        onValueChange = { onAccountConfigChange(accountConfig.copy(targetTileLevel = it.toInt())) },
                        valueRange = 1f..9f,
                        steps = 7
                    )
                    Text("Ветка Академии и тир войск")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AcademyBranch.entries.forEach { branch ->
                            FilterChip(
                                selected = accountConfig.academyBranch == branch,
                                onClick = { onAccountConfigChange(accountConfig.copy(academyBranch = branch)) },
                                label = { Text(branch.ruLabel) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TroopTier.entries.forEach { tier ->
                            FilterChip(
                                selected = accountConfig.troopTier == tier,
                                onClick = { onAccountConfigChange(accountConfig.copy(troopTier = tier)) },
                                label = { Text(tier.label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            item {
                SectionCard("Термоконтроль (Thermal Guard)") {
                    Text(
                        String.format(
                            Locale.US,
                            "Порог охлаждения: %.1f°C (возобновление при %.1f°C)",
                            globalSettings.maxTempCelsius,
                            globalSettings.resumeTempCelsius
                        )
                    )
                    Slider(
                        value = globalSettings.maxTempCelsius,
                        onValueChange = { temp ->
                            onGlobalChange(
                                globalSettings.copy(
                                    maxTempCelsius = temp,
                                    resumeTempCelsius = (temp - 3.5f).coerceAtLeast(33f)
                                )
                            )
                        },
                        valueRange = 37f..45f
                    )
                    Text("Пауза между циклами: ${globalSettings.cyclePauseSec} сек")
                    Slider(
                        value = globalSettings.cyclePauseSec.toFloat(),
                        onValueChange = { onGlobalChange(globalSettings.copy(cyclePauseSec = it.toInt())) },
                        valueRange = 5f..60f
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = onLaunchOverlayAndCapture,
                        modifier = Modifier.weight(1f),
                        enabled = accessibilityReady && overlayReady
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Запустить HUD")
                    }
                    OutlinedButton(onClick = onStopService, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Stop, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Стоп сервис")
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0D0F12))) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color(0xFF00E676))
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}
