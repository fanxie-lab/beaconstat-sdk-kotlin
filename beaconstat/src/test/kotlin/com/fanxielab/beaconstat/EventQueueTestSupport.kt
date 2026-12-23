package com.fanxielab.beaconstat

import java.io.File

internal fun ev(name: String, props: Map<String, String>? = null, id: String? = null) =
    Event(
        id = id ?: java.util.UUID.randomUUID().toString().lowercase(),
        name = name,
        time = "2026-04-19T10:30:00.000Z",
        properties = props,
    )

internal class LogSink {
    val lines = mutableListOf<String>()
    val log: (String) -> Unit = { synchronized(lines) { lines.add(it) } }
}

internal fun queue(file: File, max: Int = 500, sink: LogSink = LogSink()) = EventQueue(file, max, sink.log)
