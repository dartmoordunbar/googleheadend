package io.github.tvhtv.reminders

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import io.github.tvhtv.ui.MainActivity
import io.github.tvhtv.ui.TvhTheme
import io.github.tvhtv.ui.fmtTime
import kotlinx.coroutines.delay

/** Small prompt shown over whatever is on screen when a reminder fires. */
class ReminderActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val channelUuid = intent.getStringExtra("channelUuid").orEmpty()
        val channelName = intent.getStringExtra("channelName").orEmpty()
        val title = intent.getStringExtra("title").orEmpty()
        val start = intent.getLongExtra("start", 0)

        setContent {
            TvhTheme {
                val watch = remember { FocusRequester() }
                LaunchedEffect(Unit) {
                    runCatching { watch.requestFocus() }
                    delay(90_000) // don't linger if nobody is watching
                    finish()
                }
                Box(Modifier.fillMaxSize().padding(48.dp), contentAlignment = Alignment.BottomEnd) {
                    Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.width(620.dp)) {
                        Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Reminder  ·  starts ${fmtTime(start)}", style = MaterialTheme.typography.labelLarge)
                            Text(title, style = MaterialTheme.typography.headlineSmall)
                            Text(channelName, style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 12.dp)) {
                                Button(onClick = {
                                    startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("tvhtv://channel/$channelUuid"), this@ReminderActivity, MainActivity::class.java)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                    finish()
                                }, modifier = Modifier.focusRequester(watch)) { Text("Watch now") }
                                OutlinedButton(onClick = { finish() }) { Text("Dismiss") }
                            }
                        }
                    }
                }
            }
        }
    }
}
