package com.dawoyan.roomik.core

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * How the resident finds its way: a fine clearance grid over the floor (walls with their thickness, doorways, furniture
 * and pillars), a shortest path that prefers the middle of rooms and corridors over hugging walls, then smoothed into
 * straight runs. The body is kept [RADII] mm clear of everything; a tighter clearance is only tried when the
 * comfortable one cannot get through (a narrow door, crowded furniture).
 */
object ResidentNavigation {
    data class Diagnosis(val rooms: Int, val doors: Int, val exteriorEntry: Boolean, val points: Int, val lengthMm: Int, val reason: String)

    private val EXCLUDED = setOf("YARD", "BALCONY", "GARAGE")
    /** Body clearance tiers, mm: comfortable first, squeezing through only when needed. */
    private val RADII = doubleArrayOf(240.0, 170.0, 110.0)
    /** Below this clearance a step costs more, so routes keep off walls and furniture when there is room. */
    private const val COMFORT = 550.0
    /** How close to a piece of furniture counts as being at it, mm. */
    private const val ITEM_REACH = 450.0
    private val SEATS = setOf("fridge", "toilet", "bed", "bed1", "sofa", "chair")

    /** Centre of the exterior side of the first house door, and its outward direction. */
    fun exteriorDoor(plan: Plan): Pair<P, P>? {
        val rooms = Rooms.detect(plan)
        return Interior.openings(plan).values.flatten().asSequence().filter { it.opening.kind == OpeningKind.DOOR }.mapNotNull { o ->
            val a = plan.pos(o.wall.a) ?: return@mapNotNull null
            val b = plan.pos(o.wall.b) ?: return@mapNotNull null
            val dir = (b - a).norm()
            val mid = a + dir * ((o.t0 + o.t1) / 2.0)
            val normal = dir.left()
            val offset = o.wall.thickness / 2.0 + 650.0
            val left = rooms.any { Geo.inside(mid + normal * offset, it.polygon) }
            val right = rooms.any { Geo.inside(mid - normal * offset, it.polygon) }
            if (left == right) null else {
                val outward = if (left) normal * -1.0 else normal
                (mid + outward * offset) to outward
            }
        }.firstOrNull()
    }

    fun diagnose(plan: Plan): Diagnosis {
        val rooms = Rooms.detect(plan).filter { it.info?.type?.name !in EXCLUDED }
        val doors = Interior.openings(plan).values.flatten().count { it.opening.kind != OpeningKind.WINDOW }
        val path = route(plan)
        val outside = path.firstOrNull()?.let { p -> rooms.none { Geo.inside(p, it.polygon) } } ?: false
        val length = path.zipWithNext().sumOf { (a, b) -> (b - a).len }.toInt()
        val reason = when {
            rooms.isEmpty() -> "no_detected_indoor_room"
            doors == 0 -> "no_usable_door"
            !outside -> "no_safe_exterior_entry_found"
            path.size < 2 -> "no_walkable_route"
            else -> "exterior_entry_route_found"
        }
        return Diagnosis(rooms.size, doors, outside, path.size, length, reason)
    }

    /**
     * Walk to the vacuum, then sweep every indoor room that can be reached from it, nearest room first, in rows, and
     * bring the vacuum back. Rooms closed off from the vacuum are skipped rather than spoiling the whole job.
     * Empty only when the vacuum itself cannot be reached.
     */
    fun cleaningRoute(plan: Plan, from: P, vacuum: P): List<P> {
        val g = Grid(plan, listOf(from, vacuum))
        if (g.indoor.none { Geo.inside(vacuum, it.polygon) }) return emptyList()
        for (r in RADII) {
            val toVacuum = g.pathTo(r, from, g.goalFor(r, vacuum)) ?: continue
            val home = toVacuum.cells.last()
            // the vacuum stays in the house: no sweeping the yard, no walking round outside with it
            g.inside = g.indoorMask()
            val dist = g.search(r, home, null).first
            val out = toVacuum.points.toMutableList()
            var cur = home
            val rooms = g.indoor.map { room -> g.sweep(r, room, dist) }.filter { it.isNotEmpty() }.toMutableList()
            while (rooms.isNotEmpty()) {
                val here = g.at(cur)
                val next = rooms.minByOrNull { (g.at(it.first()) - here).len }!!
                rooms.remove(next)
                for (w in next) g.leg(r, cur, w)?.let { out += it.drop(1); cur = w }
            }
            g.leg(r, cur, home)?.let { out += it.drop(1) }
            g.inside = null
            return dedupe(out)
        }
        return emptyList()
    }

    /**
     * From [from] to [destination] (a floor point, or a piece of furniture when it falls inside one: then to beside it).
     * With neither given: from just outside the front door (or the main room) to the furthest bed/fridge/sofa…
     * Empty when there is no way.
     */
    fun route(plan: Plan, from: P? = null, destination: P? = null): List<P> {
        val g = Grid(plan, listOfNotNull(from, destination))
        if (g.indoor.isEmpty()) return emptyList()
        for (r in RADII) {
            if (from != null && destination != null) {
                val p = g.pathTo(r, from, g.goalFor(r, destination)) ?: continue
                val pts = p.points.toMutableList()
                if (g.item(destination) == null && g.clearAt(destination) >= r && g.los(r, pts.last(), destination)) pts += destination
                return dedupe(pts)
            }
            val startPoint = from ?: g.entryPoint(r) ?: g.mainRoomPoint(r) ?: continue
            val start = g.snap(r, startPoint) ?: continue
            val dist = g.search(r, start, null)
            val d = dist.first
            val end = if (destination != null) g.goalFor(r, destination).filter { d[it].isFinite() }.minByOrNull { d[it] } ?: continue
            else plan.items.filter { it.kind in SEATS }.mapNotNull { item ->
                g.goalFor(r, P(item.x.toDouble(), item.y.toDouble())).filter { d[it].isFinite() }.minByOrNull { d[it] }
            }.maxByOrNull { d[it] }
                ?: g.indoorCells(r).filter { d[it].isFinite() }.maxByOrNull { d[it] }
                ?: start
            val cells = g.trace(dist.second, start, end)
            val smooth = g.smooth(r, cells)
            return dedupe(listOf(startPoint) + smooth)
        }
        return emptyList()
    }

    private fun dedupe(points: List<P>): List<P> = points.fold(mutableListOf()) { acc, p -> if (acc.isEmpty() || (acc.last() - p).len > 1.0) acc += p; acc }

    private class Path(val cells: List<Int>, val points: List<P>)

    private class Grid(val plan: Plan, extra: List<P>) {
        val rooms = Rooms.detect(plan)
        val indoor = rooms.filter { it.info?.type?.name !in EXCLUDED }
        private val doors = Interior.openings(plan)
        private val walls = plan.walls.mapNotNull { w ->
            val a = plan.pos(w.a); val b = plan.pos(w.b)
            if (a == null || b == null || (b - a).len < 1.0) null else Triple(w, a, b)
        }
        /** Passable spans along each wall (doors, passages, gates), as the walking check counts them. */
        private val passable = walls.associate { (w, _, _) -> w.id to doors[w.id].orEmpty().filter { it.opening.kind != OpeningKind.WINDOW }.map { it.t0 to it.t1 } }
        /** Solid pieces of every wall, with their half thickness. */
        /** Fence lines between their gates: solid like walls, the gates are the ways through. */
        private val fenceLines: List<Triple<P, P, Double>> = plan.fences.flatMap { f ->
            val half = (if (f.kind == FenceKind.STONE || f.kind == FenceKind.BRICK) f.thickness else 80) / 2.0
            Fences.pieces(f).flatMap { piece -> piece.zipWithNext { u, v -> Triple(u, v, half) } }
        }
        private val solid: List<Triple<P, P, Double>> = fenceLines + walls.flatMap { (w, a, b) ->
            val len = (b - a).len; val dir = (b - a) * (1.0 / len)
            val out = mutableListOf<Triple<P, P, Double>>(); var t = 0.0
            for ((t0, t1) in passable[w.id].orEmpty().sortedBy { it.first }) { if (t0 > t) out += Triple(a + dir * t, a + dir * t0, w.thickness / 2.0); t = max(t, t1) }
            if (t < len) out += Triple(a + dir * t, b, w.thickness / 2.0)
            out
        }
        val items = plan.items.filter { it.z < 1000 && it.kind != "robot_vacuum" }.map { it to Interior.corners(it) }
        private val blockers: List<List<P>> = items.map { it.second } + plan.pillars.map { p ->
            val hw = p.w / 2.0; val hd = p.d / 2.0; val c = P(p.x.toDouble(), p.y.toDouble())
            listOf(c + P(-hw, -hd), c + P(hw, -hd), c + P(hw, hd), c + P(-hw, hd))
        }
        val x0: Double; val y0: Double; val cell: Double; val nx: Int; val ny: Int
        val clear: DoubleArray

        init {
            val pts = walls.flatMap { listOf(it.second, it.third) } + rooms.flatMap { it.polygon } + extra + fenceLines.flatMap { listOf(it.first, it.second) }
            val pad = 2500.0
            val minX = (pts.minOfOrNull { it.x } ?: 0.0) - pad; val minY = (pts.minOfOrNull { it.y } ?: 0.0) - pad
            val maxX = (pts.maxOfOrNull { it.x } ?: 0.0) + pad; val maxY = (pts.maxOfOrNull { it.y } ?: 0.0) + pad
            cell = min(200.0, max(100.0, max(maxX - minX, maxY - minY) / 260.0))
            x0 = minX; y0 = minY
            nx = ceil((maxX - minX) / cell).toInt() + 1; ny = ceil((maxY - minY) / cell).toInt() + 1
            clear = DoubleArray(nx * ny) { i -> clearAt(at(i)) }
        }

        fun at(i: Int) = P(x0 + (i % nx) * cell, y0 + (i / nx) * cell)
        fun index(p: P): Int? {
            val x = Math.round((p.x - x0) / cell).toInt(); val y = Math.round((p.y - y0) / cell).toInt()
            return if (x in 0 until nx && y in 0 until ny) y * nx + x else null
        }

        /** Free distance from [p] to the nearest wall face, furniture or pillar; negative inside one. */
        fun clearAt(p: P): Double {
            var d = Double.MAX_VALUE
            for ((a, b, half) in solid) { val v = Geo.distToSegment(p, a, b) - half; if (v < d) d = v }
            for (poly in blockers) {
                if (Geo.inside(p, poly)) return -1.0
                for (k in poly.indices) { val v = Geo.distToSegment(p, poly[k], poly[(k + 1) % poly.size]); if (v < d) d = v }
            }
            return d
        }

        /** Whether a straight step crosses a wall anywhere but well inside a doorway (the same rule as [Interior.canWalk]). */
        fun crossesWall(a: P, b: P): Boolean = fenceLines.any { (u, v, _) -> Geo.intersect(a, b, u, v) != null } || walls.any { (w, wa, wb) ->
            val x = Geo.intersect(a, b, wa, wb) ?: return@any false
            val t = (x - wa).len
            passable[w.id].orEmpty().none { (t0, t1) -> t > t0 + 100 && t < t1 - 100 }
        }

        fun los(r: Double, a: P, b: P): Boolean {
            if (crossesWall(a, b)) return false
            val n = max(1, ceil((b - a).len / (cell * 0.5)).toInt())
            for (k in 1 until n) {
                val i = index(a + (b - a) * (k.toDouble() / n)) ?: return false
                if (clear[i] < r || inside?.get(i) == false) return false
            }
            return true
        }

        fun item(p: P): Pair<Item, List<P>>? = items.lastOrNull { Geo.inside(p, it.second) }

        /** Cells that count as having arrived: beside the furniture at [p], or close to the floor point [p]. */
        fun goalFor(r: Double, p: P): List<Int> {
            val hit = item(p)
            val reach = if (hit != null) ITEM_REACH + cell else 600.0
            val span = if (hit != null) max(hit.first.w, hit.first.d) / 2.0 + reach else reach
            val out = ArrayList<Int>()
            val cx = Math.round((p.x - x0) / cell).toInt(); val cy = Math.round((p.y - y0) / cell).toInt(); val k = ceil(span / cell).toInt()
            for (y in max(0, cy - k)..min(ny - 1, cy + k)) for (x in max(0, cx - k)..min(nx - 1, cx + k)) {
                val i = y * nx + x
                if (clear[i] < r) continue
                val q = at(i)
                if (hit != null) {
                    val poly = hit.second
                    val near = poly.indices.map { j -> Geo.project(q, poly[j], poly[(j + 1) % poly.size]).first }.minByOrNull { (it - q).len }!!
                    if ((near - q).len <= reach && !crossesWall(q, near)) out += i
                } else if ((q - p).len <= reach && !crossesWall(q, p)) out += i
            }
            return out
        }

        /** The nearest free cell that [p] can step onto without going through a wall (it may start inside a bed). */
        fun snap(r: Double, p: P): Int? {
            val cx = Math.round((p.x - x0) / cell).toInt(); val cy = Math.round((p.y - y0) / cell).toInt(); val k = ceil(1500.0 / cell).toInt()
            var best: Int? = null; var bd = Double.MAX_VALUE
            for (y in max(0, cy - k)..min(ny - 1, cy + k)) for (x in max(0, cx - k)..min(nx - 1, cx + k)) {
                val i = y * nx + x
                if (clear[i] < r) continue
                val d = (at(i) - p).len
                if (d < bd && !crossesWall(p, at(i))) { bd = d; best = i }
            }
            return best
        }

        /** Dijkstra over free cells; stops at the first goal reached when [goals] is given. */
        /** When set, only these cells may be walked (the house's rooms and their doorways). */
        var inside: BooleanArray? = null
        fun indoorMask(): BooleanArray = BooleanArray(nx * ny) { i ->
            val p = at(i)
            indoor.any { room -> Geo.inside(p, room.polygon) } || doors.values.flatten().any { opening ->
                if (opening.opening.kind == OpeningKind.WINDOW) false else {
                    val a = plan.pos(opening.wall.a)
                    val b = plan.pos(opening.wall.b)
                    if (a == null || b == null) false else {
                        val dir = (b - a).norm()
                        val mid = a + dir * ((opening.t0 + opening.t1) / 2.0)
                        val normal = dir.left()
                        val offset = opening.wall.thickness / 2.0 + 350.0
                        val connectsRooms = indoor.any { Geo.inside(mid + normal * offset, it.polygon) } &&
                            indoor.any { Geo.inside(mid - normal * offset, it.polygon) }
                        connectsRooms && abs((p - mid).x * normal.x + (p - mid).y * normal.y) <= offset &&
                            abs((p - mid).x * dir.x + (p - mid).y * dir.y) <= (opening.t1 - opening.t0) / 2.0
                    }
                }
            }
        }

        fun search(r: Double, start: Int, goals: BooleanArray?): Pair<DoubleArray, IntArray> {
            val dist = DoubleArray(nx * ny) { Double.POSITIVE_INFINITY }
            val parent = IntArray(nx * ny) { -1 }
            dist[start] = 0.0; parent[start] = start
            val q = PriorityQueue<Pair<Double, Int>>(compareBy { it.first }); q.add(0.0 to start)
            val s2 = sqrt(2.0)
            while (q.isNotEmpty()) {
                val (d, i) = q.poll()
                if (d > dist[i]) continue
                if (goals != null && goals[i]) break
                val x = i % nx; val y = i / nx
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val xx = x + dx; val yy = y + dy
                    if (xx !in 0 until nx || yy !in 0 until ny) continue
                    val n = yy * nx + xx
                    if (clear[n] < r || inside?.get(n) == false) continue
                    if (dx != 0 && dy != 0 && (clear[y * nx + xx] < r || clear[yy * nx + x] < r)) continue
                    val step = (if (dx != 0 && dy != 0) s2 else 1.0) * cell
                    val cost = step * (1.0 + 2.0 * max(0.0, (COMFORT - clear[n]) / COMFORT))
                    if (d + cost < dist[n]) { dist[n] = d + cost; parent[n] = i; q.add(dist[n] to n) }
                }
            }
            return dist to parent
        }

        fun trace(parent: IntArray, start: Int, end: Int): List<Int> {
            val out = ArrayList<Int>(); var i = end
            while (i != start) { out += i; i = parent[i]; if (i < 0) return emptyList() }
            out += start; out.reverse(); return out
        }

        /** Straight runs instead of cell-by-cell steps, keeping the same clearance. */
        fun smooth(r: Double, cells: List<Int>): List<P> {
            if (cells.size <= 2) return cells.map(::at)
            val out = mutableListOf(at(cells[0])); var i = 0
            while (i < cells.size - 1) {
                var j = i + 1
                while (j + 1 < cells.size && los(r, at(cells[i]), at(cells[j + 1]))) j++
                out += at(cells[j]); i = j
            }
            return out
        }

        fun pathTo(r: Double, from: P, goals: List<Int>): Path? {
            if (goals.isEmpty()) return null
            val start = snap(r, from) ?: return null
            val mask = BooleanArray(nx * ny); goals.forEach { mask[it] = true }
            val (dist, parent) = search(r, start, mask)
            val end = goals.filter { dist[it].isFinite() }.minByOrNull { dist[it] } ?: return null
            val cells = trace(parent, start, end)
            if (cells.isEmpty()) return null
            val pts = smooth(r, cells)
            return Path(cells, if ((pts.first() - from).len > 1.0) listOf(from) + pts else pts)
        }

        /** Points from cell [a] to cell [b]: straight when clear, else around. */
        fun leg(r: Double, a: Int, b: Int): List<P>? {
            if (a == b) return listOf(at(a))
            if (los(r, at(a), at(b))) return listOf(at(a), at(b))
            val mask = BooleanArray(nx * ny); mask[b] = true
            val (dist, parent) = search(r, a, mask)
            if (!dist[b].isFinite()) return null
            return smooth(r, trace(parent, a, b))
        }

        /** Rows across [room], alternating direction, only where the resident can get from the vacuum. */
        fun sweep(r: Double, room: Room, dist: DoubleArray): List<Int> {
            val xs = room.polygon.map { it.x }; val ys = room.polygon.map { it.y }
            val s = sqrt(abs(room.area) / 10.0).coerceIn(800.0, 1500.0)
            val rows = mutableListOf<List<Int>>()
            var y = ys.min() + s / 2; var flip = false
            while (y < ys.max()) {
                val row = mutableListOf<Int>(); var x = xs.min() + s / 2
                while (x < xs.max()) {
                    val p = P(x, y)
                    if (Geo.inside(p, room.polygon)) {
                        val i = snap(r, p)?.takeIf { dist[it].isFinite() && clear[it] >= 550.0 && Geo.inside(at(it), room.polygon) && (at(it) - p).len < s / 2 }
                        if (i != null && i !in row) row += i
                    }
                    x += s
                }
                rows += if (flip) row.reversed() else row; flip = !flip; y += s
            }
            return rows.flatten()
        }

        fun indoorCells(r: Double): List<Int> = clear.indices.filter { clear[it] >= r && indoor.any { room -> Geo.inside(at(it), room.polygon) } }

        /** Just outside a door that has a room on one side and the outdoors on the other. */
        fun entryPoint(r: Double): P? = doors.values.flatten().asSequence().filter { it.opening.kind != OpeningKind.WINDOW }.mapNotNull { o ->
            val a = plan.pos(o.wall.a) ?: return@mapNotNull null; val b = plan.pos(o.wall.b) ?: return@mapNotNull null
            val dir = (b - a).norm(); val mid = a + dir * ((o.t0 + o.t1) / 2.0)
            val off = o.wall.thickness / 2.0 + 700.0
            val left = mid + dir.left() * off; val right = mid - dir.left() * off
            val li = rooms.any { Geo.inside(left, it.polygon) }; val ri = rooms.any { Geo.inside(right, it.polygon) }
            if (li == ri) null else snap(r, if (li) right else left)?.let(::at)?.takeIf { p -> rooms.none { Geo.inside(p, it.polygon) } }
        }.firstOrNull()

        fun mainRoomPoint(r: Double): P? {
            val room = indoor.maxByOrNull { room -> plan.items.count { Geo.inside(P(it.x.toDouble(), it.y.toDouble()), room.polygon) } * 10000.0 + room.area } ?: return null
            return snap(r, room.anchor)?.let(::at)?.takeIf { Geo.inside(it, room.polygon) }
        }
    }
}
