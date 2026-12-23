package com.fanxielab.beaconstat

/**
 * Swift 1.3's log lines for an ingest report (`BeaconstatCore.logServerReport`), in its order. Indexes
 * refer to the batch as encoded; one the batch does not cover is shown as `#<index>`. Only names, keys
 * and reason codes appear, never values.
 */
internal fun ingestReportLines(report: IngestReport, batch: List<Event>): List<String> {
    val lines = ArrayList<String>()
    if (report.unreadableEntries > 0) lines += "could not read ${report.unreadableEntries} entries of the ingest report"
    fun label(index: Int?): String = when {
        index == null -> "#?"
        index in batch.indices -> batch[index].name
        else -> "#$index"
    }
    for (r in report.rejections) lines += "server dropped event \"${label(r.index)}\": ${r.reason}"
    for (a in report.adjustments) {
        val renamed = a.reason == "renamed"
        lines += when (a.field) {
            "name" -> if (renamed) {
                "server renamed event \"${a.from ?: label(a.index)}\" → \"${a.to ?: "?"}\""
            } else {
                "server dropped event \"${label(a.index)}\": ${a.reason}"
            }
            "properties" -> if (renamed) {
                "server renamed property \"${a.from ?: "?"}\" → \"${a.to ?: "?"}\" on \"${label(a.index)}\""
            } else {
                "server dropped property \"${a.key ?: "?"}\" on \"${label(a.index)}\": ${a.reason}"
            }
            "environment" -> if (renamed) {
                "server renamed environment key \"${a.from ?: "?"}\" → \"${a.to ?: "?"}\""
            } else {
                "server dropped environment key \"${a.key ?: "?"}\": ${a.reason}"
            }
            else -> "server adjusted ${a.field}: ${a.reason}"
        }
    }
    if (report.adjustmentsTruncated > 0) {
        lines += "ingest report truncated: ${report.adjustmentsTruncated} more adjustments not shown"
    }
    return lines
}
