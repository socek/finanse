package io.github.socek.finanse

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.socek.finanse.data.Storage
import io.github.socek.finanse.ui.App
import io.github.socek.finanse.ui.AppState
import io.github.socek.finanse.ui.FinanseTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val storage = Storage.get(this)
        setContent {
            FinanseTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    // Baza otwiera się w tle: kopia przy starcie i migracje mogą chwilę potrwać.
                    val opened by produceState<Result<Unit>?>(null) {
                        value = withContext(Dispatchers.IO) { runCatching { storage.db; Unit } }
                    }
                    val result = opened
                    when {
                        result == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        result.isFailure -> Column(
                            Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text("Nie udało się otworzyć bazy danych.", style = MaterialTheme.typography.titleMedium)
                            Text(result.exceptionOrNull()?.message.orEmpty(), modifier = Modifier.padding(top = 8.dp))
                        }
                        else -> {
                            val app = remember { AppState(storage) }
                            App(app)
                        }
                    }
                }
            }
        }
    }
}
