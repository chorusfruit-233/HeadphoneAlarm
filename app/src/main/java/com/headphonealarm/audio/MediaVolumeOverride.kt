package com.headphonealarm.audio

/** Tracks a temporary change to the active headphone output's media volume. */
internal class MediaVolumeOverride {
    private data class Boost(val route: Int, val original: Int, val applied: Int)

    private var boost: Boost? = null

    fun clear() {
        boost = null
    }

    fun observe(current: Int, route: Int) {
        val previous = boost ?: return
        if (route != previous.route || current != previous.applied) clear()
    }

    /** Record the readback of a successful write after verifying the active output. */
    fun recordIncrease(before: Int, after: Int, route: Int) {
        observe(before, route)
        if (after > before) {
            boost = Boost(route, boost?.original ?: before, after)
        } else {
            observe(after, route)
        }
    }

    /**
     * Android's stream volume getter and setter target the active output. Recheck the route
     * after reading its volume so that a disconnect during that read cancels the restoration.
     */
    fun restoreIfOwned(currentRoute: () -> Int?, readVolume: () -> Int?, restore: (Int) -> Unit) {
        val previous = boost ?: return
        clear()
        if (currentRoute() != previous.route || readVolume() != previous.applied) return
        if (currentRoute() == previous.route) restore(previous.original)
    }
}
