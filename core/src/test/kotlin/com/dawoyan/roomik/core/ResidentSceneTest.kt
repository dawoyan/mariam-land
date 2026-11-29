package com.dawoyan.roomik.core

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ResidentSceneTest {
    @Test fun residentRouteAndMeshStayInsideRoom() {
        val plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 6000, 4000)
        val room = Rooms.detect(plan).single()
        val start = assertNotNull(Mesh.residentPosition(plan, 0))
        val end = assertNotNull(Mesh.residentPosition(plan, 40))
        assertTrue((end - start).len > 1000.0)
        for (step in 0..40) assertTrue(Geo.inside(assertNotNull(Mesh.residentPosition(plan, step)), room.polygon))
        val mesh = Mesh.build(plan, residentFloor = 0)
        assertTrue(mesh.residentParts.isNotEmpty())
        assertNotNull(mesh.feedingFood)
        assertTrue(mesh.feedingFood!!.last < mesh.openCount)
        assertTrue(mesh.residentParts.all { it.first >= mesh.groundCount && it.last < mesh.openCount })
    }

    @Test fun simpleViewKeepsLampsWhenWiringIsHidden() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 4000, 3000)
        plan = assertNotNull(PlanOps.addPoint(plan, PointKind.LAMP, P(2000.0, 1500.0), 1000.0))
        assertTrue(Mesh.build(plan, hidden = setOf(Layer.ELECTRIC)).lights.isNotEmpty())
    }

    @Test fun residentCanReachFurnitureThroughAnInteriorDoor() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 4000, 4000)
        plan = PlanOps.addRect(plan, 4000, 0, 8000, 4000)
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(4000.0, 2000.0), 500.0))
        plan = PlanOps.addItem(plan, "fridge", 6800, 1800)
        plan = PlanOps.addItem(plan, "bed", 1200, 1800)
        val route = ResidentNavigation.route(plan)
        assertTrue(route.size > 1)
        assertTrue(route.zipWithNext().all { (a, b) -> Interior.canWalk(plan, a, b) })
        assertTrue(route.any { it.x < 4000 } && route.any { it.x > 4000 })
    }

    @Test fun cleaningVisitsConnectedRoomsAndSkipsClosedOffRooms() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 4000, 4000)
        plan = PlanOps.addRect(plan, 4000, 0, 8000, 4000)
        val start = P(1000.0, 2000.0)
        val vacuum = P(2000.0, 2000.0)
        val closed = ResidentNavigation.cleaningRoute(plan, start, vacuum)
        assertTrue(closed.size > 2)
        assertTrue(closed.all { it.x < 4000 })
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(4000.0, 2000.0), 500.0))
        val route = ResidentNavigation.cleaningRoute(plan, start, vacuum)
        assertTrue(route.any { it.x < 4000 } && route.any { it.x > 4000 })
        assertTrue(route.zipWithNext().all { (a, b) -> Interior.canWalk(plan, a, b) })
    }

    @Test fun bothVacuumsCanBePlacedAndRendered() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 4000, 3000)
        plan = PlanOps.addItem(plan, "vacuum", 1000, 1000)
        plan = PlanOps.addItem(plan, "robot_vacuum", 2000, 1000)
        assertTrue(plan.items.map { it.kind }.containsAll(listOf("vacuum", "robot_vacuum")))
        assertTrue(plan.items.all { Furniture.parts(it).isNotEmpty() })
        assertTrue(Mesh.build(plan).vertexCount > 0)
    }

    @Test fun exteriorDoorProducesAPathFromOutsideIntoTheHouse() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 5000, 4000)
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(2500.0, 0.0), 500.0))
        plan = PlanOps.addItem(plan, "fridge", 3500, 2500)
        val room = Rooms.detect(plan).single()
        val route = ResidentNavigation.route(plan)
        assertTrue(route.size > 1)
        assertTrue(!Geo.inside(route.first(), room.polygon))
        assertTrue(route.drop(1).any { Geo.inside(it, room.polygon) })
        assertTrue(route.zipWithNext().all { (a, b) -> Interior.canWalk(plan, a, b) })
        assertTrue(ResidentNavigation.diagnose(plan).exteriorEntry)
    }

    @Test fun exteriorDoorPointIsOutsideAndDoorsHaveMovableLeaves() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 5000, 4000)
        assertTrue(ResidentNavigation.exteriorDoor(plan) == null)
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(2500.0, 0.0), 500.0))
        val (outside, direction) = assertNotNull(ResidentNavigation.exteriorDoor(plan))
        assertTrue(Rooms.detect(plan).none { Geo.inside(outside, it.polygon) })
        assertTrue(direction.len > .99)
        assertTrue(Mesh.build(plan, residentFloor = 0).residentDoors.isNotEmpty())
    }

    @Test fun residentCanWalkFromHouseToDogNearExteriorDoor() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 5000, 4000)
        assertTrue(ResidentNavigation.exteriorDoor(plan) == null)
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(2500.0, 0.0), 500.0))
        val (outside, outward) = assertNotNull(ResidentNavigation.exteriorDoor(plan))
        val target = outside + outward * 800.0
        val path = ResidentNavigation.route(plan, P(2500.0, 2000.0), target)
        assertTrue(path.size > 1)
        assertTrue((path.last() - target).len < 650.0)
        assertTrue(path.zipWithNext().all { (a, b) -> Interior.canWalk(plan, a, b) })
        assertTrue(Rooms.detect(plan).none { Geo.inside(path.last(), it.polygon) })
    }

    @Test fun missingExteriorDoorProducesAnHonestDiagnostic() {
        val plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 4000, 3000)
        val diagnosis = ResidentNavigation.diagnose(plan)
        assertTrue(!diagnosis.exteriorEntry)
        assertTrue(diagnosis.reason == "no_usable_door")
    }

    @Test fun commandRoutesThroughDoorAndRejectsUnreachableRoom() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 4000, 4000)
        plan = PlanOps.addRect(plan, 4000, 0, 8000, 4000)
        val from = P(1000.0, 2000.0); val target = P(7000.0, 2000.0)
        assertTrue(ResidentNavigation.route(plan, from, target).isEmpty())
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(4000.0, 2000.0), 500.0))
        val route = ResidentNavigation.route(plan, from, target)
        assertTrue(route.size > 1)
        assertTrue((route.last() - target).len < 500.0)
        assertTrue(route.zipWithNext().all { (a, b) -> Interior.canWalk(plan, a, b) })
    }

    @Test fun residentCanLeaveBedAfterSleeping() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 5000, 4000)
        plan = PlanOps.addItem(plan, "bed", 1500, 2000)
        val bed = plan.items.single()
        val route = ResidentNavigation.route(plan, P(bed.x.toDouble(), bed.y.toDouble()), P(4000.0, 2000.0))
        assertTrue(route.size > 1)
        assertTrue((route.last() - P(4000.0, 2000.0)).len < 500)
    }

    @Test fun reachesHouseFromFarOutsideThroughDoor() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 5000, 4000)
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(2500.0, 0.0), 500.0))
        val route = ResidentNavigation.route(plan, P(2500.0, -4500.0), P(3000.0, 2500.0))
        assertTrue(route.size > 2)
        assertTrue(route.zipWithNext().all { (a, b) -> Interior.canWalk(plan, a, b) })
        assertTrue((route.last() - P(3000.0, 2500.0)).len < 500)
    }

    @Test fun closedOffTargetIsNotConsideredReachedAcrossWall() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 4000, 4000)
        plan = PlanOps.addRect(plan, 4000, 0, 8000, 4000)
        assertTrue(ResidentNavigation.route(plan, P(3600.0, 2000.0), P(4300.0, 2000.0)).isEmpty())
    }

    @Test fun doorwayWaypointsBridgeAnOffsetDoorInALargeHouse() {
        var plan = PlanOps.addRect(Plan("large", "House"), 0, 0, 4100, 3800)
        plan = PlanOps.addRect(plan, 4100, 0, 8500, 3800)
        plan = PlanOps.addRect(plan, 8500, 0, 14000, 3800)
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(4100.0, 1730.0), 500.0))
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(8500.0, 2330.0), 500.0))
        val start = P(1200.0, 2000.0); val target = P(12500.0, 2000.0)
        val route = ResidentNavigation.route(plan, start, target)
        assertTrue(route.isNotEmpty())
        assertTrue((route.last() - target).len < 700)
        assertTrue(route.zipWithNext().all { (a, b) -> Interior.canWalk(plan, a, b) })
    }

    @Test fun routeKeepsClearOfWallsAndFurniture() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 4000, 4000)
        plan = PlanOps.addRect(plan, 4000, 0, 8000, 4000)
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(4000.0, 1000.0), 500.0))
        plan = PlanOps.addItem(plan, "table", 2000, 2000)
        val route = ResidentNavigation.route(plan, P(1000.0, 3000.0), P(7000.0, 3000.0))
        assertTrue(route.size > 1)
        val walls = plan.walls.map { plan.pos(it.a)!! to plan.pos(it.b)!! }
        val table = Interior.corners(plan.items.single())
        for ((a, b) in route.zipWithNext()) for (k in 0..20) {
            val p = a + (b - a) * (k / 20.0)
            assertTrue(!Geo.inside(p, table))
            // away from walls except while passing the doorway
            if ((p - P(4000.0, 1000.0)).len > 600) assertTrue(walls.all { (wa, wb) -> Geo.distToSegment(p, wa, wb) > 150 }, "too close at $p")
        }
    }

    @Test fun reachesVacuumInAFurnishedRoomAndCleans() {
        var plan = PlanOps.addRect(Plan("test", "Home"), 0, 0, 5000, 4000)
        plan = PlanOps.addRect(plan, 5000, 0, 9000, 4000)
        plan = assertNotNull(PlanOps.addOpening(plan, OpeningKind.DOOR, P(5000.0, 3000.0), 500.0))
        plan = PlanOps.addItem(plan, "sofa", 2500, 1000)
        plan = PlanOps.addItem(plan, "table", 2500, 2300)
        plan = PlanOps.addItem(plan, "vacuum", 8600, 400)
        val v = plan.items.last()
        val route = ResidentNavigation.cleaningRoute(plan, P(800.0, 3200.0), P(v.x.toDouble(), v.y.toDouble()))
        assertTrue(route.size > 4)
        assertTrue(route.any { it.x > 5000 } && route.any { it.x < 5000 })
        assertTrue(route.zipWithNext().all { (a, b) -> Interior.canWalk(plan, a, b) })
    }
}
