package com.sachinbaria.easyvoice
// PortDirect's per-call log line names the service's reading mode. The harness sets it the way
// the test does; nothing else about the service is reachable from the port.
object EasyVoiceTtsService {
    @Volatile @JvmField var modeInt = 0
}
