// See run.sh. Two stores, real Jetpack DataStore files, and the app's own migration body lifted
// out of LangStore by gen.py.
//
// WHAT IT MEASURES, in the app's own words (finding 42): "the scan result ... is a value in the
// same Preferences file as every setting, so every settings write rewrites it".
//   1. the migration: a file written the old way (the scan inside the settings file) comes back
//      with the scan in its own file and NOT in the settings file;
//   2. the write path: a scan saved the new way is in the scan file and not in the settings file;
//   3. both values still round-trip, so the move costs nothing that is read.
@file:Suppress("UNUSED_PARAMETER")
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File

//LIFTED//

fun main() {
    val dir = java.nio.file.Files.createTempDirectory("ev-scanblob").toFile()
    val settingsFile = File(dir, "easy_voice_settings.preferences_pb")
    val scanFile = File(dir, "easy_voice_scan.preferences_pb")
    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    val settings: DataStore<Preferences> = PreferenceDataStoreFactory.create(scope = scope, produceFile = { settingsFile })
    val scan: DataStore<Preferences> = PreferenceDataStoreFactory.create(scope = scope, produceFile = { scanFile })
    val key = stringPreferencesKey("scan_memory")

    // The scan result at the size the app saves: about 49 KB for 550 voices.
    val blob = StringBuilder("{\"v\":1,\"engines\":[")
    var i = 0
    while (blob.length < 49_000) { if (i > 0) blob.append(','); blob.append("\"com.engine.").append(i++).append("\"") }
    blob.append("],\"voices\":{}}")
    val blobText = blob.toString()

    // THE OLD WAY: the scan inside the settings file, exactly as an earlier build left it.
    runBlocking {
        settings.edit { p ->
            p[stringPreferencesKey("speed_eng")] = "100"
            // EV_NEG=nooldblob: THE FIXTURE IS WRITTEN WITHOUT THE SCAN, which is what a silent fixture looks like from
            // the checks' side - every "the settings file no longer holds it" is then true of a file that never held it.
            // The precondition guard below is what has to notice (2026-12-25).
            if (System.getenv("EV_NEG") != "nooldblob") p[key] = blobText
        }
    }
    val oldSize = settingsFile.length()
    // THE FIXTURE'S OWN PRECONDITION, CHECKED BEFORE ANYTHING IS MEASURED (2026-12-25): the old file has to contain the
    // scan before the migration can be said to have moved it. If this write ever goes quiet, every check below passes
    // for the wrong reason - "the settings file no longer holds it" is trivially true of a file that never held it.
    val oldHadBlob = String(settingsFile.readBytes(), Charsets.ISO_8859_1).contains("com.engine.")

    // 1. THE MIGRATION, through the app's own body.
    runBlocking { migrateScan(settings, scan, key) }
    val migrated = runBlocking { scan.data.first()[key] }
    val leftBehind = runBlocking { settings.data.first()[key] }
    val settingsAfter = settingsFile.length()
    val scanSize = scanFile.length()

    // 2. THE WRITE PATH: a scan saved now goes to the scan's own file.
    val second = blobText.replace("com.engine.0", "com.engine.9")
    runBlocking { scan.edit { it[key] = second } }
    val written = runBlocking { scan.data.first()[key] }
    val settingsBytes = settingsFile.readBytes()
    val blobInSettings = String(settingsBytes, Charsets.ISO_8859_1).contains("com.engine.")

    // 3. NOTHING THAT IS READ WAS LOST.
    runBlocking { settings.edit { p -> p[stringPreferencesKey("speed_eng")] = "120" } }
    val speed = runBlocking { settings.data.first()[stringPreferencesKey("speed_eng")] }

    println("settings file with the scan in it (the old way): " + oldSize + " bytes")
    println("settings file after the migration:               " + settingsAfter + " bytes")
    println("the scan's own file:                             " + scanSize + " bytes")
    println("the migration carried the scan across:           " + (migrated == blobText))
    println("the settings file no longer holds it:            " + (leftBehind == null))
    println("a scan saved now reaches the scan file:          " + (written == second))
    println("the settings file CONTAINS the scan:             " + blobInSettings)
    println("one setting still round-trips:                   " + (speed == "120"))

    // THE CHECKS AS NAMES, SO THE VERDICT CAN SAY WHICH ONE FAILED (2026-12-25). This harness printed "PASS"/"FAIL" and
    // nothing else, so the runner had no figure to quote and a red could only be read from a log nobody has.
    val checks = linkedMapOf(
        "the migration carried the scan across" to (migrated == blobText),
        "the settings file no longer holds it" to (leftBehind == null),
        "a scan saved now reaches the scan file" to (written == second),
        "the settings file does not contain the scan" to (!blobInSettings),
        "one setting still round-trips" to (speed == "120"))
    val failedNames = checks.filterValues { !it }.keys
    scope.cancel()
    if (!oldHadBlob || oldSize == 0L) {
        println("CANNOT SEE: the old settings file did not hold the scan ($oldSize bytes, blob present: $oldHadBlob), so a migration that moved nothing would read as a pass")
        kotlin.system.exitProcess(1)
    }
    println(if (failedNames.isEmpty()) "PASS" else "FAIL")
    if (failedNames.isEmpty()) {
        println("HARNESS VERDICT: PASS scanblob checks=${checks.size} fails=0")
    } else {
        println("HARNESS VERDICT: FAIL scanblob checks=${checks.size} fails=${failedNames.size} failed=" + failedNames.joinToString(",") { it.replace(" ", "+") })
        kotlin.system.exitProcess(1)
    }
}
