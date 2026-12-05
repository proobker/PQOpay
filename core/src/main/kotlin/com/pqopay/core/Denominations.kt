package com.pqopay.core

/**
 * Bonds can't be split offline, so loaded money is minted into cash-like denominations.
 * Amounts are minor units (paisa). The rupee values follow Nepal's notes and coins, from
 * Rs 1000 down to Rs 1; below that a few paisa values make any amount payable exactly.
 */
object Denominations {
    val STANDARD = longArrayOf(
        100_000, 50_000, 10_000, 5_000, 2_000, 1_000, 500, 200, 100, 50, 25, 10, 5, 1,
    )

    fun split(amount: Long): List<Long> {
        require(amount > 0) { "amount must be positive" }
        val out = ArrayList<Long>()
        var left = amount
        for (d in STANDARD) {
            while (left >= d) {
                out += d
                left -= d
            }
        }
        return out
    }

    /**
     * Picks bonds that add up to exactly [target], or returns null. Prefers bonds that
     * expire soonest so old money gets spent first. Wallets hold tens of bonds, not
     * thousands, so a pruned depth-first search is plenty.
     */
    fun pickExact(bonds: List<BondChain>, target: Long): List<BondChain>? {
        if (target <= 0) return null
        val sorted = bonds.sortedWith(compareByDescending<BondChain> { it.amount }.thenBy { it.bond.expiresAt })
        val suffix = LongArray(sorted.size + 1)
        for (i in sorted.indices.reversed()) suffix[i] = suffix[i + 1] + sorted[i].amount
        if (suffix[0] < target) return null

        val picked = ArrayList<BondChain>()
        var steps = 0

        fun search(start: Int, left: Long): Boolean {
            if (left == 0L) return true
            if (++steps > 200_000) return false
            var lastTried = -1L
            for (i in start until sorted.size) {
                val a = sorted[i].amount
                if (suffix[i] < left) return false
                if (a > left || a == lastTried) continue
                lastTried = a
                picked += sorted[i]
                if (search(i + 1, left - a)) return true
                picked.removeAt(picked.size - 1)
            }
            return false
        }

        return if (search(0, target)) picked.toList() else null
    }
}
