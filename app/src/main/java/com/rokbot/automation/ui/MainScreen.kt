package com.rokbot.automation.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import com.rokbot.automation.core.vision.YoloDetection
import com.rokbot.automation.core.vision.GemFieldAnalyzer
import kotlin.math.roundToInt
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
    onStopService: () -> Unit,
    visionModelStatus: String,
    visionImageReady: Boolean,
    visionPreview: Bitmap?,
    visionDetections: List<YoloDetection>,
    visionBusy: Boolean,
    visionError: String?,
    onImportVisionModel: () -> Unit,
    onPickVisionImage: () -> Unit,
    onRunVisionTest: () -> Unit
) {
    var expandedSwipeMenuIndex by remember { mutableStateOf(-1) }

    val gemField = remember(visionDetections) {
        GemFieldAnalyzer.analyze(visionDetections)
    }
    val gemDispatchPlan = remember(
        gemField,
        accountConfig.totalMarchSlots,
        accountConfig.maxGemGatherMarches
    ) {
        GemFieldAnalyzer.plan(
            gemField,
            accountConfig.totalMarchSlots,
            accountConfig.maxGemGatherMarches
        )
    }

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
                SectionCard("Нейросетевое зрение • YOLO") {
                    Text("Модель: $visionModelStatus", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onImportVisionModel, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(5.dp))
                            Text("Загрузить ONNX")
                        }
                        OutlinedButton(onClick = onPickVisionImage, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Image, contentDescription = null)
                            Spacer(Modifier.width(5.dp))
                            Text("Скриншот")
                        }
                    }
                    Button(
                        onClick = onRunVisionTest,
                        enabled = visionModelStatus.startsWith("Готова") && visionImageReady && !visionBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (visionBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        } else {
                            Icon(Icons.Rounded.Visibility, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(if (visionBusy) "Распознавание..." else "Проверить распознавание")
                    }
                    visionError?.let {
                        Text(it, color = Color(0xFFFF5252), style = MaterialTheme.typography.bodySmall)
                    }
                    if (visionPreview != null) {
                        Text("Обнаружено объектов: ${visionDetections.size}")
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "Гемы: ${gemField.gemCount} (дальний масштаб: ${gemField.distantGems.size}, приближённый: ${gemField.zoomedGems.size})",
                                color = Color(0xFFB8E986),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "Марши: собирают ${gemField.marches.farming} • идут ${gemField.marches.marching} • свободны ${gemField.marches.idle} • домой ${gemField.marches.returning} • атака ${gemField.marches.attacking}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "Кнопки: «В город» ${gemField.cityButtonCount} • «Найти» ${gemField.findButtonCount} • «Сбор» ${gemField.gatherButtonCount}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "Следующий сценарий: ${gemDispatchPlan.nextStep.title}",
                                color = if (
                                    gemDispatchPlan.nextStep == com.rokbot.automation.core.vision.GemNextStep.USE_EXISTING_MARCH ||
                                    gemDispatchPlan.nextStep == com.rokbot.automation.core.vision.GemNextStep.CREATE_NEW_MARCH
                                ) Color(0xFFB8E986) else Color.LightGray,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                gemDispatchPlan.nextStep.detail,
                                color = Color.Gray,
                                style = MaterialTheme.typography.bodySmall
                            )
                            gemDispatchPlan.actions.forEachIndexed { index, action ->
                                Text(
                                    "${index + 1}. $action",
                                    color = Color.LightGray,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        Image(
                            bitmap = visionPreview.asImageBitmap(),
                            contentDescription = "Результат YOLO",
                            modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                            contentScale = ContentScale.Fit
                        )
                        visionDetections.take(15).forEach { detection ->
                            Text(
                                "${detection.label} • ${String.format(Locale.US, "%.1f%%", detection.confidence * 100f)} • X=${detection.bounds.centerX().toInt()}, Y=${detection.bounds.centerY().toInt()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.LightGray
                            )
                        }
                    } else if (visionImageReady) {
                        Text("Скриншот загружен. Нажми «Проверить распознавание».", color = Color.Gray)
                    } else {
                        Text("Сначала загрузи best.onnx, затем выбери скриншот игры.", color = Color.Gray)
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
                SectionCard("Режим работы") {
                    ModuleType.entries.filter { it == ModuleType.RESOURCE_GATHERING }.forEach { module ->
                        val enabled = module in accountConfig.enabledModules
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(module.title, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    if (accountConfig.enableGemDispatch) "Автосканирование карты и гемосбор"
                                    else "Наблюдение за картой и состоянием маршей",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.Gray
                                )
                                Text(
                                    "Повторная проверка примерно каждые 15 секунд",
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
                SectionCard("Походы для гемосбора") {
                    Text(
                        "Всего походов в аккаунте: ${accountConfig.totalMarchSlots}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = accountConfig.totalMarchSlots.coerceIn(1, 7).toFloat(),
                        onValueChange = { raw ->
                            val total = raw.roundToInt().coerceIn(1, 7)
                            onAccountConfigChange(
                                accountConfig.copy(
                                    totalMarchSlots = total,
                                    maxGemGatherMarches = accountConfig.maxGemGatherMarches.coerceAtMost(total)
                                )
                            )
                        },
                        valueRange = 1f..7f,
                        steps = 5
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Одновременно на гемах: ${accountConfig.maxGemGatherMarches.coerceIn(1, accountConfig.totalMarchSlots.coerceIn(1, 7))}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (accountConfig.totalMarchSlots.coerceIn(1, 7) > 1) {
                        Slider(
                            value = accountConfig.maxGemGatherMarches
                                .coerceIn(1, accountConfig.totalMarchSlots.coerceIn(1, 7)).toFloat(),
                            onValueChange = { raw ->
                                val maxGather = raw.roundToInt().coerceIn(
                                    1,
                                    accountConfig.totalMarchSlots.coerceIn(1, 7)
                                )
                                onAccountConfigChange(accountConfig.copy(maxGemGatherMarches = maxGather))
                            },
                            valueRange = 1f..accountConfig.totalMarchSlots.coerceIn(1, 7).toFloat(),
                            steps = (accountConfig.totalMarchSlots.coerceIn(1, 7) - 2).coerceAtLeast(0)
                        )
                    } else {
                        Text("При одном походе лимит гемосбора автоматически равен одному.", color = Color.Gray)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Автосканирование и автоматический гемосбор")
                            Text(
                                "Свайпы → Gem-z-out/Gem-zoom → сбор → отправка марша",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray
                            )
                        }
                        Switch(
                            checked = accountConfig.enableGemDispatch,
                            onCheckedChange = { enabled ->
                                onAccountConfigChange(accountConfig.copy(enableGemDispatch = enabled))
                            }
                        )
                    }
                    Text(
                        "По умолчанию выключено. Включай только после проверки экранов и кнопок.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFFCC80)
                    )
                    Text(
                        "Возвращающийся марш с коричневым значком уже доступен для переназначения; зелёная кирка означает сбор.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                }
            }

            item {
                SectionCard("Маршрут автосканирования карты") {
                    Text(
                        "После каждого свайпа бот ждёт заданное время, сканирует новый кадр и переходит к следующему направлению, если гемов нет.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                    accountConfig.gemScanSequence.forEachIndexed { index, step ->
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("${index + 1}.", color = Color.LightGray)
                                Box {
                                    OutlinedButton(onClick = { expandedSwipeMenuIndex = index }) {
                                        Text(step.direction.title)
                                    }
                                    DropdownMenu(
                                        expanded = expandedSwipeMenuIndex == index,
                                        onDismissRequest = { expandedSwipeMenuIndex = -1 }
                                    ) {
                                        GemSwipeDirection.entries.forEach { direction ->
                                            DropdownMenuItem(
                                                text = { Text(direction.title) },
                                                onClick = {
                                                    val next = accountConfig.gemScanSequence.toMutableList()
                                                    next[index] = step.copy(direction = direction)
                                                    onAccountConfigChange(accountConfig.copy(gemScanSequence = next))
                                                    expandedSwipeMenuIndex = -1
                                                }
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                IconButton(
                                    enabled = index > 0,
                                    onClick = {
                                        val next = accountConfig.gemScanSequence.toMutableList()
                                        val item = next.removeAt(index)
                                        next.add(index - 1, item)
                                        onAccountConfigChange(accountConfig.copy(gemScanSequence = next))
                                    }
                                ) {
                                    Icon(Icons.Rounded.ArrowUpward, contentDescription = "Переместить выше")
                                }
                                IconButton(
                                    enabled = index < accountConfig.gemScanSequence.lastIndex,
                                    onClick = {
                                        val next = accountConfig.gemScanSequence.toMutableList()
                                        val item = next.removeAt(index)
                                        next.add(index + 1, item)
                                        onAccountConfigChange(accountConfig.copy(gemScanSequence = next))
                                    }
                                ) {
                                    Icon(Icons.Rounded.ArrowDownward, contentDescription = "Переместить ниже")
                                }
                                IconButton(
                                    enabled = accountConfig.gemScanSequence.size > 1,
                                    onClick = {
                                        val next = accountConfig.gemScanSequence.toMutableList()
                                        next.removeAt(index)
                                        onAccountConfigChange(accountConfig.copy(gemScanSequence = next))
                                    }
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Удалить шаг")
                                }
                            }
                            Text("Количество свайпов: ${step.count}", style = MaterialTheme.typography.bodySmall)
                            Slider(
                                value = step.count.coerceIn(1, 10).toFloat(),
                                onValueChange = { raw ->
                                    val next = accountConfig.gemScanSequence.toMutableList()
                                    next[index] = step.copy(count = raw.roundToInt().coerceIn(1, 10))
                                    onAccountConfigChange(accountConfig.copy(gemScanSequence = next))
                                },
                                valueRange = 1f..10f,
                                steps = 8
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            val next = accountConfig.gemScanSequence + GemScanStep(GemSwipeDirection.LEFT, 1)
                            onAccountConfigChange(accountConfig.copy(gemScanSequence = next.take(8)))
                        },
                        enabled = accountConfig.gemScanSequence.size < 8,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Добавить направление")
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Задержка после свайпа: ${accountConfig.gemScanPauseMs} мс",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = accountConfig.gemScanPauseMs.coerceIn(500L, 5000L).toFloat(),
                        onValueChange = { raw ->
                            onAccountConfigChange(accountConfig.copy(gemScanPauseMs = raw.toLong()))
                        },
                        valueRange = 500f..5000f
                    )
                    Text(
                        "Один проход ограничен 32 свайпами. После отправки марша бот отдаляет карту и запускает следующий проход.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                }
            }

            item {
                SectionCard("Параметры поиска гемов") {
                    Text("Модель ищет залежи всех уровней на обоих масштабах карты.")
                    Text(
                        "Приоритет уровня не задаётся: выбирается одна из реально обнаруженных залежей.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                    Text(
                        "При включённом автоматическом режиме бот обрабатывает Gem-z-out и Gem-zoom, открывает карточку залежи, нажимает «Сбор» и отправляет доступный марш.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFFCC80)
                    )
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
                    Text("Пауза после обычных задач (гемосбор её не использует): ${globalSettings.cyclePauseSec} сек")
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
