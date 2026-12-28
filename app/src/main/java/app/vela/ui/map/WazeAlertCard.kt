package app.vela.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.roundToPx
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import app.vela.R
import app.vela.ui.WazeAlerts
import app.vela.ui.dpadHighlight

@Composable
internal fun WazeAlertCard() {
    val alert = WazeAlerts.selectedAlert.value ?: return
    val ageMillis = (System.currentTimeMillis() - alert.reportedAtMillis).coerceAtLeast(0L)
    val age = if (ageMillis < 60_000L) {
        stringResource(R.string.waze_alert_age_now)
    } else {
        stringResource(R.string.waze_alert_age_minutes, (ageMillis / 60_000L).toInt())
    }
    val popupOffset = with(LocalDensity.current) { 12.dp.roundToPx() }
    Popup(
        alignment = Alignment.TopCenter,
        offset = IntOffset(0, popupOffset),
        onDismissRequest = { WazeAlerts.selectedAlert.value = null },
    ) {
        Card(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 16.dp).widthIn(max = 360.dp),
            shape = RoundedCornerShape(18.dp),
        ) {
            Row(
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.waze_alert_card_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.waze_alert_detail, alert.subtypeName, age, alert.thumbsUp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                TextButton(
                    onClick = { WazeAlerts.selectedAlert.value = null },
                    modifier = Modifier.dpadHighlight(RoundedCornerShape(50)),
                ) {
                    Text(stringResource(R.string.waze_alert_close))
                }
            }
        }
    }
}
