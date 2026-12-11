package pl.jardol.e2stream.desktop

internal fun canDropBackground(
    key: String,
    visible: Set<String>,
    blocked: Set<String>,
    current: String?,
    recording: Boolean,
    recordingStarts: Int,
): Boolean =
    recordingStarts == 0 && !recording && key != current && (key !in visible || key in blocked)
