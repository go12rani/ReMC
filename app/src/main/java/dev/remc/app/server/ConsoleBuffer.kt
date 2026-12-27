package dev.remc.app.server

/** Thread-safe ring buffer of console lines with monotonically increasing sequence numbers. */
class ConsoleBuffer(private val capacity: Int = 2000) {
    private val lines = ArrayDeque<String>()
    private var firstSeq = 0L

    @Synchronized fun add(line: String) {
        lines.addLast(line)
        if (lines.size > capacity) { lines.removeFirst(); firstSeq++ }
    }

    @Synchronized fun nextSeq(): Long = firstSeq + lines.size

    /**
     * Returns (nextSeq, lines with seq >= since). A `since` older than the buffer start is clamped; one past the end
     * comes from a page that outlived the app process (numbering restarted), so it gets everything.
     */
    @Synchronized fun read(since: Long): Pair<Long, List<String>> {
        val start = if (since > firstSeq + lines.size) firstSeq else since.coerceAtLeast(firstSeq)
        val skip = (start - firstSeq).toInt()
        return (firstSeq + lines.size) to lines.drop(skip)
    }
}
