package app.chennaitwo.data

import kotlin.math.roundToLong

/** A stretch of map line ((lat, lon) points) and the routes (indices into the input, ascending) that run along all of it. */
class LinePiece(val coords: List<Pair<Double, Double>>, val routes: List<Int>) {
    val shared get() = routes.size > 1
}

/**
 * Splits routes into pieces so that stretches several routes share can be drawn once, dashed in each route's colour
 * side by side, while stretches only one route uses stay solid. Points within ~1 m count as the same point,
 * and a stretch is shared whichever way each route travels it.
 */
object RouteOverlap {
    private fun key(p: Pair<Double, Double>) = (p.first * 1e5).roundToLong() to (p.second * 1e5).roundToLong()

    private fun segKey(a: Pair<Long, Long>, b: Pair<Long, Long>) =
        if (a.first < b.first || (a.first == b.first && a.second <= b.second)) a to b else b to a

    fun split(paths: List<List<Pair<Double, Double>>>): List<LinePiece> {
        val users = HashMap<Pair<Pair<Long, Long>, Pair<Long, Long>>, MutableSet<Int>>()
        for ((r, path) in paths.withIndex()) {
            for (i in 0 until path.size - 1) {
                val a = key(path[i]); val b = key(path[i + 1])
                if (a != b) users.getOrPut(segKey(a, b)) { sortedSetOf() }.add(r)
            }
        }
        val out = ArrayList<LinePiece>()
        for ((r, path) in paths.withIndex()) {
            var run = ArrayList<Pair<Double, Double>>()
            var sig: List<Int>? = null
            fun flush() {
                val s = sig
                // A stretch shared by several routes is emitted once, by the first of them.
                if (s != null && run.size > 1 && s.first() == r) {
                    val canon = if (key(run.first()).let { f -> key(run.last()).let { l -> f.first < l.first || (f.first == l.first && f.second <= l.second) } }) run else run.reversed()
                    out += LinePiece(canon, s)
                }
                run = ArrayList(); sig = null
            }
            for (i in 0 until path.size - 1) {
                val a = key(path[i]); val b = key(path[i + 1])
                if (a == b) continue
                val s = users.getValue(segKey(a, b)).toList()
                if (s != sig) { flush(); sig = s; run.add(path[i]) }
                run.add(path[i + 1])
            }
            flush()
        }
        return out
    }
}
