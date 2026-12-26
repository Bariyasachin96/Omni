package com.sachinbaria.easyvoice

// THE THREE CHECKS, ON A SCREEN HE CAN HEAR (2026-12-25).
//
// Every row is a SENTENCE, because the owner is blind and the row is a TalkBack
// utterance before it is a picture: "CLD2 score call: proven, 1181 and 1102, as
// expected", not "score: PASS". Each row's semantics are one node with one
// description, the same shape AdvancedScreen's switches use, so a swipe reads it
// once and in full.
//
// THE CAVEAT IS ABOVE THE VALUES, in plain words, because the whole port has been
// about things that look like coverage and are not.
//
// NO STRING RESOURCES AND NO ICONS, deliberately: the app's copy lives in res/,
// this screen is one of a kind, and hard-coded English keeps the change inside
// Kotlin where it can be read. The app has no Hindi resources today, so the copy
// is plain English rather than a half-translation.
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog

// What a row says when it is spoken. One function so the sentence and the value
// cannot drift apart.
internal fun spoken(result: CheckResult): String = when (result.state) {
    CheckState.PASS -> result.name + ": proven" + if (result.got.isNotEmpty()) ", " + result.got + ", as expected" else ""
    CheckState.FAIL -> result.name + ": failed. Got " + result.got + ", expected " + result.want
    CheckState.COULD_NOT_RUN -> result.name + ": could not run. " + result.why
}

@Composable
fun DetectorChecksScreen(onDismiss: () -> Unit, iso3Of: (String) -> String) {
    var report by remember { mutableStateOf<CheckReport?>(null) }
    LaunchedEffect(Unit) { report = DetectorChecks.run(Detectors.cld2, iso3Of) }
    Dialog(onDismissRequest = onDismiss) {
        Surface {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            ) {
                // THE WORDS ARE IN strings.xml (2026-12-26). They were English literals
                // here, and a Text() literal cannot be translated; the spoken form of the
                // running line is its own string because a reader hears no full stop.
                Text(
                    stringResource(R.string.detector_checks_proves),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                val r = report
                if (r == null) {
                    val running = stringResource(R.string.detector_checks_running)
                    val runningSpoken = stringResource(R.string.detector_checks_running_spoken)
                    Text(running, modifier = Modifier.clearAndSetSemantics {
                        contentDescription = runningSpoken
                    })
                } else {
                    for (result in r.results) {
                        Text(
                            spoken(result),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .clearAndSetSemantics { contentDescription = spoken(result) }
                        )
                    }
                    Text(
                        r.summary(),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .clearAndSetSemantics { contentDescription = r.summary() }
                    )
                }
            }
        }
    }
}
