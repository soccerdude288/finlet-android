package app.finlet.core.store

/**
 * Walkable paths for fast travel. Starts from the solver's [WalkGraph], drops
 * every edge that would pass through a shelf (the Swift graph attaches a bay to
 * the nearest aisle node even when a gondola is between), reconnects what that
 * leaves alone, and straightens the result. Build it off the main thread.
 */
class StoreRouter(private val world: StoreWorld, graph: WalkGraph) {
    private val nodeX: FloatArray
    private val nodeZ: FloatArray
    private val links: List<MutableList<Int>>

    /** The graph's nodes that a body can stand on. */
    val nodeCount: Int get() = nodeX.size

    init {
        val kept = graph.nodes.indices.filter { world.isClear(graph.nodes[it].x, graph.nodes[it].z, RADIUS) }
        val renumber = IntArray(graph.nodes.size) { -1 }
        kept.forEachIndexed { new, old -> renumber[old] = new }
        nodeX = FloatArray(kept.size) { graph.nodes[kept[it]].x }
        nodeZ = FloatArray(kept.size) { graph.nodes[kept[it]].z }
        links = List(kept.size) { ArrayList() }
        for (edge in graph.edges) {
            val a = renumber[edge.a]
            val b = renumber[edge.b]
            if (a >= 0 && b >= 0 && visible(a, b)) link(a, b)
        }
        connectComponents()
    }

    private fun visible(a: Int, b: Int) = world.isSegmentClear(nodeX[a], nodeZ[a], nodeX[b], nodeZ[b], RADIUS)

    private fun link(a: Int, b: Int) {
        links[a].add(b)
        links[b].add(a)
    }

    private fun distance(a: Int, b: Int): Float = ShelfMap.flat(nodeX[a] - nodeX[b], nodeZ[a] - nodeZ[b])

    /** Joins every separate piece to the rest by its shortest clear link. */
    private fun connectComponents() {
        val n = nodeCount
        val component = IntArray(n) { -1 }
        while (true) {
            component.fill(-1)
            var count = 0
            for (i in 0 until n) {
                if (component[i] >= 0) continue
                flood(i, count++, component)
            }
            if (count <= 1) return
            // Join the smallest piece first, so one pass adds one link.
            val sizes = IntArray(count)
            for (c in component) sizes[c]++
            var joined = false
            for (piece in (0 until count).sortedBy { sizes[it] }) {
                var bestA = -1
                var bestB = -1
                var best = Float.MAX_VALUE
                for (a in 0 until n) {
                    if (component[a] != piece) continue
                    for (b in 0 until n) {
                        if (component[b] == piece) continue
                        val d = distance(a, b)
                        if (d < best && visible(a, b)) {
                            best = d
                            bestA = a
                            bestB = b
                        }
                    }
                }
                if (bestA >= 0) {
                    link(bestA, bestB)
                    joined = true
                    break
                }
            }
            if (!joined) return
        }
    }

    private fun flood(start: Int, id: Int, component: IntArray) {
        val queue = IntArray(nodeCount)
        var head = 0
        var tail = 0
        queue[tail++] = start
        component[start] = id
        while (head < tail) {
            for (m in links[queue[head++]]) {
                if (component[m] < 0) {
                    component[m] = id
                    queue[tail++] = m
                }
            }
        }
    }

    /** True when every node can reach every other. */
    val isConnected: Boolean
        get() {
            if (nodeCount == 0) return true
            val component = IntArray(nodeCount) { -1 }
            flood(0, 0, component)
            return component.none { it < 0 }
        }

    /**
     * A walkable polyline (x0, z0, x1, z1, ...) from one point to another, or
     * null when there is none. Every segment keeps [RADIUS] from every solid.
     */
    fun route(fromX: Float, fromZ: Float, toX: Float, toZ: Float): FloatArray? {
        if (world.isSegmentClear(fromX, fromZ, toX, toZ, RADIUS)) return floatArrayOf(fromX, fromZ, toX, toZ)
        val n = nodeCount
        val cost = FloatArray(n) { Float.MAX_VALUE }
        val previous = IntArray(n) { -1 }
        val done = BooleanArray(n)
        val goal = entries(toX, toZ)
        if (goal.isEmpty()) return null
        for (i in entries(fromX, fromZ)) cost[i] = ShelfMap.flat(nodeX[i] - fromX, nodeZ[i] - fromZ)
        val exit = FloatArray(n) { -1f }
        for (i in goal) exit[i] = ShelfMap.flat(nodeX[i] - toX, nodeZ[i] - toZ)
        var bestEnd = -1
        var bestTotal = Float.MAX_VALUE
        while (true) {
            var at = -1
            for (i in 0 until n) if (!done[i] && cost[i] < Float.MAX_VALUE && (at < 0 || cost[i] < cost[at])) at = i
            if (at < 0 || cost[at] >= bestTotal) break
            done[at] = true
            if (exit[at] >= 0f && cost[at] + exit[at] < bestTotal) {
                bestTotal = cost[at] + exit[at]
                bestEnd = at
            }
            for (m in links[at]) {
                val c = cost[at] + distance(at, m)
                if (c < cost[m]) {
                    cost[m] = c
                    previous[m] = at
                }
            }
        }
        if (bestEnd < 0) return null
        val nodes = ArrayList<Int>()
        var at = bestEnd
        while (at >= 0) {
            nodes.add(at)
            at = previous[at]
        }
        nodes.reverse()
        val xs = FloatArray(nodes.size + 2)
        val zs = FloatArray(nodes.size + 2)
        xs[0] = fromX
        zs[0] = fromZ
        nodes.forEachIndexed { i, node ->
            xs[i + 1] = nodeX[node]
            zs[i + 1] = nodeZ[node]
        }
        xs[xs.size - 1] = toX
        zs[zs.size - 1] = toZ
        return straighten(xs, zs)
    }

    /** The nearest few nodes a straight walk reaches from a point. */
    private fun entries(x: Float, z: Float): List<Int> {
        val out = ArrayList<Int>(ENTRY_LINKS)
        val order = (0 until nodeCount).sortedBy { ShelfMap.flat(nodeX[it] - x, nodeZ[it] - z) }
        for (i in order) {
            if (world.isSegmentClear(x, z, nodeX[i], nodeZ[i], RADIUS)) {
                out.add(i)
                if (out.size == ENTRY_LINKS) break
            }
        }
        return out
    }

    /** Skips every waypoint a straight walk can pass by. */
    private fun straighten(xs: FloatArray, zs: FloatArray): FloatArray {
        val out = ArrayList<Float>()
        var at = 0
        out.add(xs[0])
        out.add(zs[0])
        while (at < xs.size - 1) {
            var next = xs.size - 1
            while (next > at + 1 && !world.isSegmentClear(xs[at], zs[at], xs[next], zs[next], RADIUS)) next--
            at = next
            out.add(xs[at])
            out.add(zs[at])
        }
        return out.toFloatArray()
    }

    companion object {
        /** Just under the walker's own clearance, so touching a shelf is not "blocked". */
        const val RADIUS = 0.45f
        private const val ENTRY_LINKS = 6
    }
}
