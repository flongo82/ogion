package io.github.flongo82.ogion.listening

/**
 * The last seconds of listening, in memory and never saved: they let the voice note start right
 * after the name, even if Ogion realizes it has been called a little later.
 * Positions count samples since listening started.
 */
class AudioRing(private val capacity: Int) {
    private val buffer = ShortArray(capacity)

    /** How many samples have been written in all: the position of the next one. */
    var position = 0L
        private set

    /** The oldest position still available. */
    val oldest: Long get() = maxOf(0L, position - capacity)

    fun write(samples: ShortArray, count: Int) {
        for (i in 0 until count) {
            buffer[((position + i) % capacity).toInt()] = samples[i]
        }
        position += count
    }

    /** The samples from [from] (inclusive) to the current position; if [from] is too old, from the oldest. */
    fun since(from: Long): ShortArray = slice(from, position)

    /** The samples from [from] (inclusive) to [to] (exclusive) already arrived and still in memory. */
    fun slice(from: Long, to: Long): ShortArray {
        val start = from.coerceIn(oldest, position)
        val end = to.coerceIn(start, position)
        return ShortArray((end - start).toInt()) { i -> buffer[((start + i) % capacity).toInt()] }
    }
}
