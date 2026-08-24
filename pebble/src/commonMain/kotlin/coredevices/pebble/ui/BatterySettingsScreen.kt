package coredevices.pebble.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coredevices.database.BatteryHistoryEntry
import coredevices.pebble.rememberLibPebble
import coredevices.pebble.services.BatteryHistoryRepository
import coredevices.pebble.services.calculateBatteryUsageSummary
import io.rebble.libpebblecommon.connection.ConnectedPebble
import io.rebble.libpebblecommon.connection.KnownPebbleDevice
import kotlinx.coroutines.flow.flowOf
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.math.roundToInt
import org.koin.compose.koinInject

@Composable
fun BatterySettingsScreen(
    topBarParams: TopBarParams,
    serial: String?,
    watchName: String?,
) {
    val libPebble = rememberLibPebble()
    val repository: BatteryHistoryRepository = koinInject()
    val watches by libPebble.watches.collectAsState()
    val selectedWatch = remember(watches, serial) {
        val knownWatches = watches.filterIsInstance<KnownPebbleDevice>()
        serial?.let { selectedSerial -> knownWatches.firstOrNull { it.serial == selectedSerial } }
            ?: knownWatches.sortedWith(PebbleDeviceComparator).firstOrNull()
    }
    val selectedSerial = serial ?: selectedWatch?.serial
    val historyFlow = remember(selectedSerial) {
        selectedSerial?.let { repository.observe(it) } ?: flowOf(emptyList())
    }
    val samples by historyFlow.collectAsState(emptyList())
    val currentBatteryLevel = (selectedWatch as? ConnectedPebble.Battery)?.batteryLevel
    val summary = remember(samples, currentBatteryLevel) {
        calculateBatteryUsageSummary(samples, currentBatteryLevel)
    }

    LaunchedEffect(Unit) {
        topBarParams.searchAvailable(null)
        topBarParams.title("Battery")
        topBarParams.actions { }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = watchName ?: selectedWatch?.name ?: "Battery life",
            style = MaterialTheme.typography.titleLarge,
        )

        CurrentBatteryCard(currentBatteryLevel, samples.lastOrNull())

        if (selectedSerial == null) {
            EmptyBatteryHistory("Connect a watch to start recording battery history.")
        } else if (samples.isEmpty()) {
            EmptyBatteryHistory("Battery history starts after this version of the app connects to your watch.")
        } else {
            Text("History", style = MaterialTheme.typography.titleMedium)
            BatteryHistoryChart(samples)
            Text(
                text = "${samples.size} local readings from this watch",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            summary?.let {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BatteryStat(
                        label = "Average drain",
                        value = "${formatDrainPerDay(it.drainPerDay)}% / day",
                        modifier = Modifier.weight(1f),
                    )
                    it.estimatedHoursRemaining?.let { hours ->
                        BatteryStat(
                            label = "Estimated remaining",
                            value = formatRemainingTime(hours),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } ?: Text(
                text = "More discharge data is needed before an estimate can be shown.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Text(
            text = "Battery history stays on this device for up to 90 days. It is not uploaded and does not require a Pebble account or diagnostic telemetry.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CurrentBatteryCard(currentBatteryLevel: Int?, latestSample: BatteryHistoryEntry?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                text = if (currentBatteryLevel == null) "Last recorded level" else "Current battery",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = currentBatteryLevel?.let { "$it%" }
                    ?: latestSample?.let { "${it.batteryLevel}%" }
                    ?: "—",
                fontSize = 42.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            if (currentBatteryLevel == null) {
                Text(
                    text = "Reconnect the watch to update this reading.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

@Composable
private fun BatteryHistoryChart(samples: List<BatteryHistoryEntry>) {
    val lineColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val background = MaterialTheme.colorScheme.surfaceContainerHighest
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    val chartSamples = remember(samples) { samples.downsampleForChart() }
    var selectedSample by remember(chartSamples) { mutableStateOf(chartSamples.lastOrNull()) }
    val density = LocalDensity.current
    val yAxisWidthPx = with(density) { 40.dp.toPx() }
    val plotRightPaddingPx = with(density) { 8.dp.toPx() }
    val textMeasurer = rememberTextMeasurer()
    val axisLabelStyle = TextStyle(fontSize = 11.sp, color = axisColor)
    val timeRange = remember(chartSamples) {
        (chartSamples.last().recordedAt - chartSamples.first().recordedAt).coerceAtLeast(1L)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Battery level (%)",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .pointerInput(chartSamples, yAxisWidthPx, plotRightPaddingPx) {
                    fun selectSample(offsetX: Float) {
                        selectedSample = chartSamples.closestToChartX(
                            x = offsetX,
                            plotLeft = yAxisWidthPx,
                            plotRight = size.width - plotRightPaddingPx,
                        )
                    }

                    detectTapGestures { offset -> selectSample(offset.x) }
                }
                .pointerInput(chartSamples, yAxisWidthPx, plotRightPaddingPx) {
                    fun selectSample(offsetX: Float) {
                        selectedSample = chartSamples.closestToChartX(
                            x = offsetX,
                            plotLeft = yAxisWidthPx,
                            plotRight = size.width - plotRightPaddingPx,
                        )
                    }

                    detectHorizontalDragGestures(
                        onDragStart = { offset -> selectSample(offset.x) },
                        onDragEnd = {},
                        onDragCancel = {},
                    ) { change, _ -> selectSample(change.position.x) }
                },
        ) {
            val plotTop = 12.dp.toPx()
            val xAxisHeight = 28.dp.toPx()
            val plotBottom = size.height - xAxisHeight
            val plotLeft = yAxisWidthPx
            val plotRight = size.width - plotRightPaddingPx
            val plotWidth = (plotRight - plotLeft).coerceAtLeast(1f)
            val plotHeight = (plotBottom - plotTop).coerceAtLeast(1f)

            drawRoundRect(
                color = background,
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
            )

            fun xForTimestamp(timestamp: Long): Float = if (chartSamples.size == 1) {
                plotLeft + plotWidth / 2
            } else {
                plotLeft + (timestamp - chartSamples.first().recordedAt).toFloat() / timeRange * plotWidth
            }

            fun yForBatteryLevel(level: Int): Float =
                plotTop + (1f - level / 100f) * plotHeight

            listOf(100, 75, 50, 25, 0).forEach { level ->
                val y = yForBatteryLevel(level)
                drawLine(
                    color = gridColor,
                    start = Offset(plotLeft, y),
                    end = Offset(plotRight, y),
                    strokeWidth = 1.dp.toPx(),
                )
                val label = textMeasurer.measure("$level%", axisLabelStyle)
                drawText(
                    textLayoutResult = label,
                    topLeft = Offset(plotLeft - label.size.width - 6.dp.toPx(), y - label.size.height / 2),
                )
            }
            drawLine(gridColor, Offset(plotLeft, plotTop), Offset(plotLeft, plotBottom), 1.dp.toPx())
            drawLine(gridColor, Offset(plotLeft, plotBottom), Offset(plotRight, plotBottom), 1.dp.toPx())

            val axisTimestamps = listOf(
                chartSamples.first().recordedAt,
                chartSamples.first().recordedAt + timeRange / 2,
                chartSamples.last().recordedAt,
            ).distinct()
            axisTimestamps.forEach { timestamp ->
                val label = textMeasurer.measure(
                    formatBatteryAxisTimestamp(timestamp, timeRange),
                    axisLabelStyle,
                )
                val labelX = (xForTimestamp(timestamp) - label.size.width / 2)
                    .coerceIn(plotLeft, plotRight - label.size.width)
                drawText(
                    textLayoutResult = label,
                    topLeft = Offset(labelX, plotBottom + 8.dp.toPx()),
                )
            }

            val path = Path()
            chartSamples.forEachIndexed { index, sample ->
                val point = Offset(xForTimestamp(sample.recordedAt), yForBatteryLevel(sample.batteryLevel))
                if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
            }
            if (chartSamples.size == 1) {
                val sample = chartSamples.first()
                drawCircle(lineColor, radius = 5.dp.toPx(), center = Offset(xForTimestamp(sample.recordedAt), yForBatteryLevel(sample.batteryLevel)))
            } else {
                drawPath(path, lineColor, style = Stroke(width = 3.dp.toPx()))
            }

            selectedSample?.let { sample ->
                val point = Offset(xForTimestamp(sample.recordedAt), yForBatteryLevel(sample.batteryLevel))
                drawLine(
                    color = axisColor,
                    start = Offset(point.x, plotTop),
                    end = Offset(point.x, plotBottom),
                    strokeWidth = 1.5.dp.toPx(),
                )
                drawCircle(background, radius = 7.dp.toPx(), center = point)
                drawCircle(lineColor, radius = 4.dp.toPx(), center = point)
            }
        }

        Text(
            text = "Recorded at",
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        selectedSample?.let { sample ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        text = "Selected reading",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${sample.batteryLevel}% at ${formatBatteryTimestamp(sample.recordedAt)}",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = "Tap or drag across the chart to inspect another reading.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun BatteryStat(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = value, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun EmptyBatteryHistory(message: String) {
    Text(
        text = message,
        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun List<BatteryHistoryEntry>.downsampleForChart(maxPoints: Int = 120): List<BatteryHistoryEntry> {
    if (size <= maxPoints) return this
    val step = (size - 1).toDouble() / (maxPoints - 1)
    return List(maxPoints) { index -> this[(index * step).roundToInt()] }
}

private fun List<BatteryHistoryEntry>.closestToChartX(
    x: Float,
    plotLeft: Float,
    plotRight: Float,
): BatteryHistoryEntry? {
    if (isEmpty()) return null
    if (size == 1) return first()

    val firstTime = first().recordedAt
    val timeRange = (last().recordedAt - firstTime).coerceAtLeast(1L)
    val plotWidth = (plotRight - plotLeft).coerceAtLeast(1f)
    val chartX = x.coerceIn(plotLeft, plotRight)
    val targetTime = firstTime + ((chartX - plotLeft) / plotWidth * timeRange).toLong()
    return minByOrNull { abs(it.recordedAt - targetTime) }
}

private fun formatBatteryAxisTimestamp(recordedAt: Long, timeRange: Long): String {
    val dateTime = Instant.fromEpochMilliseconds(recordedAt).toLocalDateTime(TimeZone.currentSystemDefault())
    return if (timeRange < 36 * 60 * 60 * 1000L) {
        formatBatteryClockTime(dateTime.hour, dateTime.minute)
    } else {
        "${batteryMonthName(dateTime.monthNumber)} ${dateTime.day}"
    }
}

private fun formatBatteryTimestamp(recordedAt: Long): String {
    val dateTime = Instant.fromEpochMilliseconds(recordedAt).toLocalDateTime(TimeZone.currentSystemDefault())
    return "${batteryMonthName(dateTime.monthNumber)} ${dateTime.day}, ${dateTime.year} at " +
        formatBatteryClockTime(dateTime.hour, dateTime.minute)
}

private fun formatBatteryClockTime(hour: Int, minute: Int): String {
    val hour12 = when (hour % 12) {
        0 -> 12
        else -> hour % 12
    }
    val meridiem = if (hour < 12) "AM" else "PM"
    return "$hour12:${minute.toString().padStart(2, '0')} $meridiem"
}

private fun batteryMonthName(month: Int): String = listOf(
    "Jan", "Feb", "Mar", "Apr", "May", "Jun",
    "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)[month - 1]

private fun formatDrainPerDay(value: Double): String = (value * 10).roundToInt().div(10.0).toString()

private fun formatRemainingTime(hours: Double): String {
    val roundedHours = hours.roundToInt().coerceAtLeast(0)
    val days = roundedHours / 24
    val remainingHours = roundedHours % 24
    return if (days > 0) "$days d $remainingHours h" else "$remainingHours h"
}
