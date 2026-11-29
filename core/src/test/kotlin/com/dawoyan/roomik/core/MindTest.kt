package com.dawoyan.roomik.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MindTest {
    @Test fun hungryResidentChoosesFood() {
        val m = Mind(needs = Need.entries.associateWith { 90.0 } + (Need.HUNGER to 5.0), updatedAt = 1)
        val rnd = java.util.Random(1)
        val picks = (1..50).map { m.choose(mapOf(Act.EAT to 3.0, Act.TV to 3.0, Act.WASH to 3.0), 13, rnd) }
        assertTrue(picks.count { it == Act.EAT } > 35)
    }

    @Test fun learnsHiddenTaste() {
        var m = Mind(taste = mapOf("dance" to 1.0, "tv" to -1.0), updatedAt = 1)
        val rnd = java.util.Random(2)
        repeat(6) { m = m.after(Act.DANCE, 19, 1, rnd).first; m = m.after(Act.TV, 19, 1, rnd).first }
        assertTrue(m.value(Act.DANCE, 3) > m.value(Act.TV, 3) + 20)
        assertTrue(m.opinions().first().first in setOf(Act.DANCE, Act.TV))
    }

    @Test fun needsRunDownAndSurviveJson() {
        val m = Mind.born(7, 0).copy(updatedAt = 1000).decayed(1000 + 10 * 60000)
        assertTrue(m.need(Need.HUNGER) < 80)
        assertEquals(m, Mind.parse(m.json()))
    }
}

class YardSmartsTest {
    @Test fun vacuumNeverLeavesTheHouse() {
        var plan = PlanOps.addRect(Plan("t", "H"), 0, 0, 4000, 4000)
        plan = PlanOps.addRect(plan, 4000, 0, 8000, 4000)
        // the two rooms are joined only through the yard, by two front doors
        plan = PlanOps.addOpening(plan, OpeningKind.DOOR, P(2000.0, 0.0), 500.0)!!
        plan = PlanOps.addOpening(plan, OpeningKind.DOOR, P(6000.0, 0.0), 500.0)!!
        val route = ResidentNavigation.cleaningRoute(plan, P(1000.0, 2000.0), P(2000.0, 2000.0))
        assertTrue(route.size > 2)
        assertTrue(route.drop(1).all { it.y > -400 }, "went out: ${route.minByOrNull { it.y }}")
        assertTrue(route.all { it.x < 4000 })
    }

    @Test fun fenceBlocksExceptAtTheGate() {
        var plan = PlanOps.addRect(Plan("t", "H"), 0, 0, 4000, 4000)
        plan = PlanOps.addOpening(plan, OpeningKind.DOOR, P(2000.0, 0.0), 500.0)!!
        val pts = listOf(Node(1, -3000, -6000), Node(2, 7000, -6000))
        plan = plan.copy(fences = listOf(Fence(1, FenceKind.PICKET, pts)))
        assertTrue(ResidentNavigation.route(plan, P(2000.0, -3000.0), P(2000.0, -8000.0)).let { r -> r.isEmpty() || r.any { it.x < -3000 || it.x > 7000 } })
        plan = plan.copy(fences = listOf(Fence(1, FenceKind.PICKET, pts, gates = listOf(Gate(5000, 1000, GateKind.WICKET)))))
        val through = ResidentNavigation.route(plan, P(2000.0, -3000.0), P(2000.0, -8000.0))
        assertTrue(through.size > 1 && (through.last() - P(2000.0, -8000.0)).len < 700)
    }
}

class CropBedsTest {
    @Test fun everyCropBedHasPlantsAndHarvest() {
        for (c in Crop.entries) {
            val parts = Yard.parts(Yard.default(c.kind), false)
            assertTrue(parts.size >= 2 && parts.all { it.tri.isNotEmpty() }, "${c.name}: ${parts.map { it.name to it.tri.size }}")
            assertTrue(c.kind.growing && c.kind.harvest)
        }
    }
}
