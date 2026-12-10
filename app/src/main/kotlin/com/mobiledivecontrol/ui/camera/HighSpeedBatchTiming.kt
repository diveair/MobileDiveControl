package com.mobiledivecontrol.ui.camera

/**
 * Constrained high-speed sessions deliver frames in batches of sourceFps / 30. On the S25 at 120 fps
 * the HAL stamps the frames inside each batch 1/240 s apart although the sensor period is
 * 8.43 ms (batch starts are true: 4 x 8.43 ms apart). Played as recorded, every batch bunches four
 * frames into 12.5 ms and then holds for 21 ms: a 30 Hz judder. Legacy hid this by writing every
 * high-speed take on a constant clock, which also cost those takes their sound.
 *
 * This puts each complete batch's frames back on the true frame period, measured from the batch
 * starts. Batch starts, real gaps between batches and the total duration are unchanged, and so is
 * the number of stts entries, so the table is rewritten in place. Anything that does not match the
 * pattern (partial first/last batches, a frame lost inside a batch, true timestamps) is left as is.
 *
 * [counts] and [deltas] are the stts entries. Returns the new deltas, or null when there is
 * nothing to correct.
 */
internal fun deinterpolatedBatchDeltas(counts: LongArray, deltas: LongArray, timeScale: Long, sourceFps: Int): LongArray? {
    require(counts.size == deltas.size)
    if (sourceFps < 60 || sourceFps > 960 || sourceFps % 30 != 0 || timeScale <= 0 || timeScale > 0xffff_ffffL) return null
    val batch = sourceFps / 30
    // Against the nominal frame period, without division rounding: short < 0.7, long > 1.3 periods.
    fun isShort(delta: Long) = delta > 0 && delta * sourceFps * 10 < timeScale * 7
    fun isLong(delta: Long) = delta * sourceFps * 10 > timeScale * 13
    // Pass 1: a complete batch is a run of short entries holding batch - 1 frames, closed by one
    // long single-frame entry. Each of its entries records the index of that closing entry.
    val closing = IntArray(counts.size) { -1 }
    val sums = ArrayList<Long>()
    var covered = 0L
    var index = 0
    while (index < counts.size) {
        if (!isShort(deltas[index])) {
            index++
            continue
        }
        var end = index
        var frames = 0L
        var sum = 0L
        while (end < counts.size && isShort(deltas[end]) && frames < batch) {
            frames += counts[end]
            sum += counts[end] * deltas[end]
            end++
        }
        if (frames == (batch - 1).toLong() && end < counts.size && counts[end] == 1L && isLong(deltas[end])) {
            for (k in index..end) closing[k] = end
            sums += sum + deltas[end]
            covered += batch
            index = end + 1
        } else {
            index = end
        }
    }
    val total = counts.sum()
    if (sums.isEmpty() || covered * 10 < total * 8) return null
    sums.sort()
    val period = (sums[sums.size / 2] + batch / 2) / batch
    // The measured period must be the nominal one (within 15 %), not a different pattern.
    if (period <= 0 || period * sourceFps * 100 < timeScale * 85 || period * sourceFps * 100 > timeScale * 115) return null
    // Pass 2: every short frame of a complete batch gets the period; the closing frame keeps the
    // rest of the batch, so the next batch start does not move.
    val result = deltas.copyOf()
    index = 0
    while (index < counts.size) {
        val end = closing[index]
        if (end < 0 || end == index) {
            index++
            continue
        }
        var shortFrames = 0L
        var sum = 0L
        for (k in index until end) {
            result[k] = period
            shortFrames += counts[k]
            sum += counts[k] * deltas[k]
        }
        val last = sum + deltas[end] - shortFrames * period
        if (last <= 0 || last > 0xffff_ffffL) {
            for (k in index until end) result[k] = deltas[k] // keep this batch as recorded
        } else {
            result[end] = last
        }
        index = end + 1
    }
    return result
}
