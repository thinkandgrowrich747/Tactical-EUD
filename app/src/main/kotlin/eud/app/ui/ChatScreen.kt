package eud.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.border
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eud.app.data.EudRepository

/** One-tap messages for when typing isn't practical. */
private val quick = listOf("OK", "Copy", "On my way", "Stay put", "Need help", "Coming back to truck", "Shot fired", "Deer down", "Meet at camp", "Heading out")

@Composable
fun ChatScreen(repo: EudRepository) {
    val team by repo.team.collectAsStateWithLifecycle()
    var text by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(team.chat.size) { if (team.chat.isNotEmpty()) list.animateScrollToItem(team.chat.size - 1) }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp), state = list) {
            if (team.chat.isEmpty()) item { Text("No messages yet. Messages go to everyone on your channel, including stock Meshtastic users.", Modifier.padding(16.dp)) }
            items(team.chat, key = { "${it.fromNode}-${it.id}-${it.timeMs}" }) { m ->
                Box(Modifier.fillMaxWidth().padding(vertical = 3.dp), contentAlignment = if (m.outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
                    Column(
                        Modifier.widthIn(max = 300.dp)
                            .background(if (m.outgoing) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface)
                            .border(1.dp, (if (m.outgoing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline).copy(alpha = 0.5f))
                            .padding(8.dp)
                    ) {
                        Text(if (m.outgoing) "> ME" else "> " + m.fromName.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(m.text)
                        val status = when { !m.outgoing -> ""; m.delivered == true -> " · ACK"; m.delivered == false -> " · NO ACK YET"; else -> "" }
                        Text(clockMs(m.timeMs) + status, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            quick.forEach { q -> AssistChip(onClick = { repo.sendChat(q) }, label = { Text(q) }) }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(text, { text = it.take(200) }, Modifier.weight(1f), placeholder = { Text("MSG ALL STATIONS") })
            Button(onClick = { repo.sendChat(text); text = "" }, enabled = text.isNotBlank(), modifier = Modifier.padding(start = 8.dp)) { Text("TX") }
        }
    }
}
