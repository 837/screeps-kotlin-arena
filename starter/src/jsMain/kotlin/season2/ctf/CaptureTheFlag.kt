package season2.ctf

import screeps.api.*
import season2.ctf.TowerUtils.withdrawFromContainerAndBringToTower
import season2.ctf.WorldState.containers
import season2.ctf.WorldState.enemyCreeps
import season2.ctf.WorldState.getEnemiesNearSpawn
import season2.ctf.WorldState.getMyDamagedCreeps
import season2.ctf.WorldState.myCreeps
import sourcemaps.runWithSourceMapSupport

@OptIn(ExperimentalJsExport::class)
@JsExport
fun loop() {
    runWithSourceMapSupport {
        gameScript.tick()
    }
}

val gameScript = CaptureTheFlag()

inline fun <T : Any> jso(block: T.() -> Unit): T = (js("{}") as T).apply(block)

class CaptureTheFlag {
    val visual = Visual(10, true)
    val creepDefenderState = mutableMapOf<Creep, CreepState>()

    data class CreepState(val shouldMoveBackToSpawn: Boolean)

    // === PHASE STABILIZATION ===
    // Prevents rapid switching between phases (jittering)
    var committedPhase: Phase = Phase.DEFEND
    var phaseEnteredTick: Int = 0
    val MIN_PHASE_DURATION = 30  // Stay in a phase for at least 30 ticks before switching

    init {
        val myCreeps = getObjectsByPrototype(Creep::class).filter { it.my }.toTypedArray()
        creepDefenderState.putAll(myCreeps.associateWith { CreepState(false) })
    }

    // Check if we can switch phases (respects commitment time)
    fun canSwitchPhase(currentTick: Int): Boolean {
        return currentTick - phaseEnteredTick >= MIN_PHASE_DURATION
    }

    // Switch to a new phase (resets commitment timer)
    fun switchPhase(newPhase: Phase, currentTick: Int) {
        if (newPhase != committedPhase) {
            committedPhase = newPhase
            phaseEnteredTick = currentTick
        }
    }

    // === OUR STRATEGIC PHASES ===
    enum class Phase {
        DEFEND,     // Stay at spawn, wait for enemies to come to us
        ENGAGE,     // Fight enemies in our zone
        PUSH,       // Go capture flags
        INTERCEPT   // Send squad to intercept flankers/neutral cappers
    }

    // === SQUAD CONFIGURATION ===
    enum class SquadConfig {
        ALL_SQUAD1,         // Everyone in one squad - max concentration
        BALANCED_SPLIT,     // 50/50 split for two directions
        MAIN_PLUS_INTERCEPT // 2/3 main defense, 1/3 intercept
    }

    fun tick() {
        visual.clear()
        // === UPDATE WORLD STATE ===
        WorldState.update()

        // Debug: print state every 100 ticks
        if (getTicks() % 25 == 0) {
            WorldState.printState()
        }

        // Draw enemy strategy on screen
        visual.text(
            "Enemy: ${WorldState.detectedEnemyStrategy} (${WorldState.enemySquadCount} squads)",
            jso { x = WorldState.mySpawnFlag.flag.x + 5; y = WorldState.mySpawnFlag.flag.y + 5 },
            jso { font = "0.8"; color = "#ff0000" }
        )


        // 1. Assign Roles by body type
        // IMPORTANT: Sort by ID to ensure consistent ordering across ticks!
        // getObjectsByPrototype doesn't guarantee order, so without sorting
        // the flag guard and carriers could change every tick causing jittering.
        val allHealers = WorldState.getMyActiveHealers().sortedBy { it.id }.map { it.creep }.toMutableList()
        val allAttackers = WorldState.getMyActiveAttackers().sortedBy { it.id }.map { it.creep }.toMutableList()
        val allRanged = WorldState.getMyActiveRanged().sortedBy { it.id }.map { it.creep }.toMutableList()
        val allCarriers = WorldState.myCreeps.filter { it.canCarry }.sortedBy { it.id }.map { it.creep }.toMutableList()

        // === FLAG GUARD: Healer on the flag - never leaves ===
        val flagGuard =
            allHealers.removeFirstOrNull() ?: allRanged.removeFirstOrNull() ?: allAttackers.removeFirstOrNull()
        // IMPORTANT: Remove flag guard from ALL lists to prevent it being assigned to combat squad
        if (flagGuard != null) {
            allHealers.remove(flagGuard)
            allAttackers.remove(flagGuard)
            allRanged.remove(flagGuard)
            allCarriers.remove(flagGuard)
        }
        if (flagGuard != null) {
            // Stay exactly on the flag (range 0)
            if (flagGuard.getRangeTo(WorldState.mySpawnFlag.flag) > 0) {
                flagGuard.moveTo(WorldState.mySpawnFlag.flag)
            }
            // Heal nearby damaged allies, or self
            val nearbyAllies = flagGuard.findInRange(WorldState.myCreeps.map { it.creep }.toTypedArray(), 3)
            val allyToHeal = nearbyAllies.filter { it.hits < it.hitsMax }.minByOrNull { it.hits }
            if (allyToHeal != null) {
                flagGuard.heal(allyToHeal)
            } else if (flagGuard.hits < flagGuard.hitsMax) {
                flagGuard.heal(flagGuard)
            }
            visual.circle(flagGuard, jso { fill = "#00ff00"; radius = 0.6 })  // Green = flag guard
        }

        // === CARRIER: Behind tower, feeding it energy ===
        val spawnTower =
            WorldState.getMyTowers().minByOrNull { it.tower.getRangeTo(WorldState.mySpawnFlag.flag) }?.tower
        val spawnContainer = if (spawnTower != null) containers.minByOrNull { it.getRangeTo(spawnTower) } else null

        val spawnCarrier = if (allCarriers.isNotEmpty() && spawnTower != null && spawnContainer != null) allCarriers.removeAt(0) else null
        // Remove carrier from ALL lists to prevent combat assignment
        if (spawnCarrier != null) {
            allHealers.remove(spawnCarrier)
            allAttackers.remove(spawnCarrier)
            allRanged.remove(spawnCarrier)
        }
        if (spawnCarrier != null && spawnTower != null && spawnContainer != null) {
            withdrawFromContainerAndBringToTower(
                spawnCarrier,
                spawnTower,
                spawnContainer,
                WorldState.mySpawnFlag.flag,
                jso { })
            visual.circle(spawnCarrier, jso { fill = "#ffff00"; radius = 0.3 })
        }

        // Second carrier - guards captured neutral flags or stays at base
        val secondCarrier = if (allCarriers.isNotEmpty()) allCarriers.removeAt(0) else null
        // Remove second carrier from ALL lists to prevent combat assignment
        if (secondCarrier != null) {
            allHealers.remove(secondCarrier)
            allAttackers.remove(secondCarrier)
            allRanged.remove(secondCarrier)
        }
        if (secondCarrier != null) {
            // Check if we have captured any neutral flags that need guarding
            val capturedNeutrals = WorldState.myCapturedFlags
            if (capturedNeutrals.isNotEmpty()) {
                // Guard the closest captured flag
                val flagToGuard = capturedNeutrals.minByOrNull { secondCarrier.getRangeTo(it.flag) }

                if (flagToGuard != null) {
                    val flagToGuardTower =
                        WorldState.getMyTowers().minByOrNull { it.tower.getRangeTo(flagToGuard.flag) }?.tower
                    val flagToGuardContainer =
                        if (flagToGuardTower != null) containers.minByOrNull { it.getRangeTo(flagToGuardTower) } else null
                    if (flagToGuardTower != null && flagToGuardContainer != null) {
                        withdrawFromContainerAndBringToTower(
                            secondCarrier,
                            flagToGuardTower,
                            flagToGuardContainer,
                            flagToGuard.flag,
                            jso { })
                        visual.circle(secondCarrier, jso { fill = "#ffff00"; radius = 0.3 })
                    }
                }

                visual.circle(secondCarrier, jso { fill = "#00ffff"; radius = 0.4 })  // Cyan = flag guard
            } else {
                // No captured flags yet - stay near spawn
                if (secondCarrier.getRangeTo(WorldState.mySpawnFlag.flag) > 2) {
                    secondCarrier.moveTo(WorldState.mySpawnFlag.flag)
                }
                visual.circle(secondCarrier, jso { fill = "#ffff00"; radius = 0.3 })
            }
        }

        // === AVAILABLE COMBAT CREEPS ===
        // Remaining creeps after flag guard and carriers
        val supportHealers = allHealers.toList()   // ~3 healers
        val rangedUnits = allRanged.toList()       // 4 ranged
        val attackerUnits = allAttackers.toList()  // 4 attackers
        val allCombatCreeps = attackerUnits + rangedUnits + supportHealers

        // === DYNAMIC SQUAD CREATION ===
        // Squads are created based on enemy situation
        val squad1 = mutableListOf<Creep>()
        val squad2 = mutableListOf<Creep>()

        // Analyze enemy situation for squad assignment
        val enemySquadCount = WorldState.enemySquadCount
        val currentTick = getTicks()
        val isEarlyGame = currentTick < 500
        val enemyStrategyNow = WorldState.detectedEnemyStrategy

        // Determine squad configuration based on enemy behavior
        val squadConfig = when {
            // Early game or defending: keep everyone together as one squad
            isEarlyGame -> SquadConfig.ALL_SQUAD1

            // Enemy has 2 squads (split attack): we need 2 squads to match
            enemySquadCount >= 2 && enemyStrategyNow == WorldState.EnemyStrategy.SPLIT_ATTACK -> SquadConfig.BALANCED_SPLIT

            // Enemy flanking: main squad defends, small intercept squad
            enemyStrategyNow == WorldState.EnemyStrategy.FLANKING -> SquadConfig.MAIN_PLUS_INTERCEPT

            // Enemy rushing directly: concentrate forces
            enemyStrategyNow == WorldState.EnemyStrategy.RUSHING -> SquadConfig.ALL_SQUAD1

            // Enemy defending or unknown: keep together until we push
            enemyStrategyNow == WorldState.EnemyStrategy.DEFENDING -> SquadConfig.ALL_SQUAD1

            // Default: balanced split for flexibility
            else -> SquadConfig.BALANCED_SPLIT
        }

        // Apply squad configuration
        when (squadConfig) {
            SquadConfig.ALL_SQUAD1 -> {
                // Everyone in squad1 - maximum concentrated force
                squad1.addAll(allCombatCreeps)
            }
            SquadConfig.BALANCED_SPLIT -> {
                // 50/50 split for handling two directions
                attackerUnits.forEachIndexed { i, c -> if (i % 2 == 0) squad1.add(c) else squad2.add(c) }
                rangedUnits.forEachIndexed { i, c -> if (i % 2 == 0) squad1.add(c) else squad2.add(c) }
                supportHealers.forEachIndexed { i, c -> if (i % 2 == 0) squad1.add(c) else squad2.add(c) }
            }
            SquadConfig.MAIN_PLUS_INTERCEPT -> {
                // Squad1 gets 2/3 of forces (main defense)
                // Squad2 gets 1/3 (intercept team)
                attackerUnits.forEachIndexed { i, c -> if (i % 3 != 2) squad1.add(c) else squad2.add(c) }
                rangedUnits.forEachIndexed { i, c -> if (i % 3 != 2) squad1.add(c) else squad2.add(c) }
                supportHealers.forEachIndexed { i, c -> if (i % 3 != 2) squad1.add(c) else squad2.add(c) }
            }
        }

        // === STRATEGY-BASED PHASE DETERMINATION ===
        val enemyStrategy = WorldState.detectedEnemyStrategy

        // === COMBAT STRENGTH (consistent for both sides) ===
        // Only count creeps that can deal damage (attack or ranged attack)
        val myActiveCombat = WorldState.getMyActiveCombat().size  // Our attackers + ranged with functional parts
        val enemyActiveCombat = WorldState.getActiveThreats().size  // Enemy attackers + ranged with functional parts

        // Threat levels consider body part health (more accurate than just counting creeps)
        val myThreatLevel = WorldState.getTotalMyThreat()
        val enemyThreatLevel = WorldState.getTotalEnemyThreat()

        // Sneak detection - ALWAYS priority
        val sneakingEnemy =
            getEnemiesNearSpawn(3).map { it.creep }.minByOrNull { it.getRangeTo(WorldState.mySpawnFlag?.flag!!) }
        val enemiesNearSpawn = getEnemiesNearSpawn(10).count()

        // === TOWER ADVANTAGE ===
        // Check if our spawn tower has energy (can help us fight)
        val spawnTowerEnergy = spawnTower?.let { it.store[RESOURCE_ENERGY] ?: 0 } ?: 0
        val hasTowerSupport = spawnTowerEnergy > 0
        val towerRange = 20  // Tower effective range

        // === SQUAD SIZE COMPARISON ===
        // Compare combat strength (only fighters, not healers)
        val enemySquadThreats = WorldState.enemySquads.map { squad ->
            squad.count { it.canAttack || it.canRangedAttack }
        }
        val largestEnemySquadCombat = enemySquadThreats.maxOrNull() ?: 0

        // Calculate total enemy HP vs our HP for creeps near spawn
        val enemiesInTowerRange = enemyCreeps.filter { it.creep.getRangeTo(WorldState.mySpawnFlag.flag) <= towerRange }
        val totalEnemyHpNear = enemiesInTowerRange.sumOf { it.hits }
        val totalMyHp = myCreeps.sumOf { it.hits }

        // We have advantage if: better threat level OR tower support OR enemy is damaged
        val threatAdvantage = myThreatLevel > enemyThreatLevel
        val combatAdvantage = myActiveCombat > enemyActiveCombat
        // Only consider enemy weakened if there ARE enemies nearby (avoid 0 < X being always true)
        val enemyWeakened = enemiesInTowerRange.isNotEmpty() && totalEnemyHpNear < totalMyHp * 0.7
        val haveAdvantage = threatAdvantage || combatAdvantage || (hasTowerSupport && enemiesInTowerRange.isNotEmpty()) || enemyWeakened

        // === DETERMINE PHASE (with stabilization) ===
        // Calculate what phase we WANT to be in
        val desiredPhase = when {
            // CRITICAL: Sneakers always trigger immediate ENGAGE (no delay)
            sneakingEnemy != null -> Phase.ENGAGE

            // === EARLY GAME (first 500 ticks): DEFENSIVE STANCE ===
            isEarlyGame && (enemyStrategy == WorldState.EnemyStrategy.DEFENDING || enemyStrategy == WorldState.EnemyStrategy.UNKNOWN) && currentTick > 200 -> {
                Phase.PUSH
            }

            isEarlyGame -> {
                if (enemiesNearSpawn > 0 && enemiesInTowerRange.any { it.creep.getRangeTo(WorldState.mySpawnFlag.flag) <= 5 }) {
                    Phase.ENGAGE
                } else {
                    Phase.DEFEND
                }
            }

            // === MID/LATE GAME ===
            enemiesNearSpawn > 0 -> {
                when {
                    hasTowerSupport && enemiesInTowerRange.isNotEmpty() -> Phase.ENGAGE
                    haveAdvantage -> Phase.ENGAGE
                    largestEnemySquadCombat >= myActiveCombat -> Phase.DEFEND
                    else -> Phase.ENGAGE
                }
            }

            enemyActiveCombat <= myActiveCombat - 4 && enemiesNearSpawn == 0 -> Phase.PUSH
            enemyWeakened && enemiesNearSpawn == 0 -> Phase.PUSH
            enemyStrategy == WorldState.EnemyStrategy.RETREATING && haveAdvantage -> Phase.PUSH
            enemyStrategy == WorldState.EnemyStrategy.DEFENDING -> Phase.PUSH
            enemyStrategy == WorldState.EnemyStrategy.FLANKING && myActiveCombat > 6 -> Phase.INTERCEPT
            enemyStrategy == WorldState.EnemyStrategy.PICKING_OFF && myActiveCombat > 6 -> Phase.INTERCEPT
            WorldState.getEnemiesGoingNeutral().isNotEmpty() -> Phase.INTERCEPT
            enemyStrategy == WorldState.EnemyStrategy.UNKNOWN && haveAdvantage -> Phase.PUSH
            else -> Phase.DEFEND
        }

        // === PHASE STABILIZATION ===
        // Only switch phases if:
        // 1. It's a CRITICAL situation (sneaker) - always switch immediately
        // 2. OR we've been in current phase long enough AND conditions warrant a change
        val isCritical = sneakingEnemy != null
        val ticksInCurrentPhase = currentTick - phaseEnteredTick

        val currentPhase = if (isCritical) {
            // Critical - switch immediately
            switchPhase(Phase.ENGAGE, currentTick)
            Phase.ENGAGE
        } else if (desiredPhase != committedPhase && ticksInCurrentPhase >= MIN_PHASE_DURATION) {
            // We want a different phase and we've been stable long enough - switch
            switchPhase(desiredPhase, currentTick)
            desiredPhase
        } else {
            // Stay in committed phase (prevents jittering)
            committedPhase
        }

        // Display current phase with more info
        val earlyGameText = if (isEarlyGame) "[EARLY]" else ""
        visual.text(
            "$earlyGameText Phase: $currentPhase | Squad: $squadConfig",
            jso { x = WorldState.mySpawnFlag.flag.x + 5; y = WorldState.mySpawnFlag.flag.y + 7 },
            jso { font = "0.6"; color = "#00ff00" }
        )
        visual.text(
            "Combat: $myActiveCombat vs $enemyActiveCombat | Tower: $spawnTowerEnergy | Tick: $currentTick",
            jso { x = WorldState.mySpawnFlag.flag.x + 5; y = WorldState.mySpawnFlag.flag.y + 9 },
            jso { font = "0.6"; color = "#ffff00" }
        )
        visual.text(
            "Squad1: ${squad1.size} | Squad2: ${squad2.size} | Threat: $myThreatLevel vs $enemyThreatLevel",
            jso { x = WorldState.mySpawnFlag.flag.x + 5; y = WorldState.mySpawnFlag.flag.y + 11 },
            jso { font = "0.5"; color = "#aaaaaa" }
        )

        // === SQUAD TARGETING BASED ON STRATEGY ===
        fun findSquadTarget(squad: List<Creep>, isSquad1: Boolean): Creep? {
            // Priority 1: Kill sneaks
            if (sneakingEnemy != null) return sneakingEnemy

            if (squad.isEmpty() || enemyCreeps.isEmpty()) return null

            // Get targetable enemies: prioritize threats (attackers/ranged), but include healers if no threats
            val targetableEnemies = WorldState.getActiveThreats().ifEmpty {
                // No combat threats left - target healers or any remaining enemies
                enemyCreeps
            }

            return when (enemyStrategy) {
                // Split attack: each squad targets closest enemy squad
                WorldState.EnemyStrategy.SPLIT_ATTACK -> {
                    val enemySquadCenters = WorldState.enemySquadCenters
                    if (enemySquadCenters.size >= 2) {
                        // Squad 1 takes closer center, Squad 2 takes other
                        val sortedCenters = enemySquadCenters.sortedBy {
                            kotlin.math.abs(it.first - WorldState.mySpawnFlag.flag.x) + kotlin.math.abs(it.second - WorldState.mySpawnFlag.flag.y)
                        }
                        val targetCenter = if (isSquad1) sortedCenters[0] else sortedCenters.getOrElse(1) { sortedCenters[0] }
                        targetableEnemies.map { it.creep }.minByOrNull {
                            kotlin.math.abs(it.x - targetCenter.first) + kotlin.math.abs(it.y - targetCenter.second)
                        }
                    } else {
                        targetableEnemies.map { it.creep }.minByOrNull { it.getRangeTo(WorldState.mySpawnFlag.flag) }
                    }
                }

                // Flanking: intercept the flankers
                WorldState.EnemyStrategy.FLANKING -> {
                    val flankers = WorldState.getEnemiesFlanking()
                    if (flankers.isNotEmpty()) {
                        flankers.minByOrNull { it.creep.getRangeTo(WorldState.mySpawnFlag.flag) }?.creep
                    } else {
                        targetableEnemies.map { it.creep }.minByOrNull { it.getRangeTo(WorldState.mySpawnFlag.flag) }
                    }
                }

                // Default: target closest enemy to spawn (increased range from 15 to 25)
                else -> targetableEnemies.map { it.creep }
                    .filter { it.getRangeTo(WorldState.mySpawnFlag.flag) <= 25 }
                    .minByOrNull { it.getRangeTo(WorldState.mySpawnFlag.flag) }
            }
        }

        val squad1Target = findSquadTarget(squad1, true)
        val squad2Target = findSquadTarget(squad2, false)

        // === SQUAD COMBAT LOGIC ===
        fun runSquadMember(creep: Creep, squadTarget: Creep?, squadMates: List<Creep>, isSquad1: Boolean) {
            val distanceToBase = creep.getRangeTo(WorldState.mySpawnFlag.flag)
            val isHealer = creep.body.any { it.type == HEAL }
            val isAttacker = creep.body.any { it.type == ATTACK }
            val isRanged = creep.body.any { it.type == RANGED_ATTACK }

            val allyToHeal = creep.findInRange(getMyDamagedCreeps().map { it.creep }.toTypedArray(), 3)
                .minByOrNull { it.hits }

            val myClosestEnemy = creep.findClosestByRange(enemyCreeps.map { it.creep }.toTypedArray())
            val distToMyEnemy = myClosestEnemy?.let { creep.getRangeTo(it) } ?: 999

            // Always do attack/heal actions if in range
            fun doAttackActions() {
                if (myClosestEnemy != null) {
                    if (isRanged && distToMyEnemy <= 3) creep.rangedAttack(myClosestEnemy)
                    if (isAttacker && distToMyEnemy <= 1) creep.attack(myClosestEnemy)
                }
            }

            fun doHealActions() {
                if (isHealer && allyToHeal != null) {
                    if (creep.getRangeTo(allyToHeal) <= 1) creep.heal(allyToHeal)
                    else creep.rangedHeal(allyToHeal)
                } else if (isHealer && creep.hits < creep.hitsMax) {
                    creep.heal(creep)
                }
            }

            when (currentPhase) {
                Phase.PUSH -> {
                    // Go capture flags, but help allies fight enemies near spawn first
                    doAttackActions()
                    doHealActions()

                    // Check if enemies are threatening our spawn area (within 50 tiles)
                    val enemiesNearSpawn = enemyCreeps.filter {
                        it.creep.getRangeTo(WorldState.mySpawnFlag.flag) <= 50
                    }
                    val closestEnemyNearSpawn = enemiesNearSpawn.minByOrNull {
                        it.creep.getRangeTo(WorldState.mySpawnFlag.flag)
                    }?.creep

                    // Target flags: prefer neutral, fallback to enemy flags
                    val targetFlag = if (WorldState.neutralFlags.isNotEmpty()) {
                        creep.findClosestByRange(WorldState.neutralFlags.map { it.flag }.toTypedArray())
                    } else if (WorldState.enemyFlags.isNotEmpty()) {
                        creep.findClosestByRange(WorldState.enemyFlags.map { it.flag }.toTypedArray())
                    } else {
                        null
                    }

                    // Priority 1: Help fight enemies near our spawn before pushing
                    if (closestEnemyNearSpawn != null) {
                        val distToSpawnEnemy = creep.getRangeTo(closestEnemyNearSpawn)
                        when {
                            isAttacker -> {
                                if (distToSpawnEnemy > 1) creep.moveTo(closestEnemyNearSpawn)
                            }

                            isRanged -> {
                                if (distToSpawnEnemy > 3) creep.moveTo(closestEnemyNearSpawn)
                            }

                            isHealer -> {
                                // Healers follow fighters
                                val nearestFighter = WorldState.getMyActiveCombat()
                                    .minByOrNull { creep.getRangeTo(it.creep) }?.creep
                                if (nearestFighter != null && creep.getRangeTo(nearestFighter) > 2) {
                                    creep.moveTo(nearestFighter)
                                }
                            }
                        }
                    }
                    // Priority 2: No enemies near spawn - push to capture flags
                    else if (targetFlag != null && distToMyEnemy > 3) {
                        creep.moveTo(targetFlag)
                    } else if (myClosestEnemy != null && distToMyEnemy <= 8) {
                        // Fight nearby enemies on the way
                        if (isAttacker && distToMyEnemy > 1) creep.moveTo(myClosestEnemy)
                        else if (isRanged && distToMyEnemy > 3) creep.moveTo(myClosestEnemy)
                    } else if (targetFlag != null) {
                        // No enemies nearby, move to flag
                        creep.moveTo(targetFlag)
                    }
                }

                Phase.ENGAGE -> {
                    // Fight enemies in our zone - FREE-FOR-ALL targeting
                    // Each creep targets their closest enemy to avoid blocking each other
                    doAttackActions()
                    doHealActions()

                    // === ANTI-KITING LOGIC ===
                    val enemyIsKiting = WorldState.isEnemyKitingHard
                    val kitingEnemies = WorldState.getEnemiesKiting()

                    // Early game + strong kiting = return to spawn, don't chase
                    if (isEarlyGame && enemyIsKiting) {
                        // Don't chase kiters in early game - return to spawn and let tower help
                        if (distanceToBase > 5) {
                            creep.moveTo(WorldState.mySpawnFlag.flag)
                        }
                        return@runSquadMember
                    }

                    // Late game + kiting = try to encircle
                    // Split creeps: some chase directly, others flank to cut off escape
                    val shouldFlank = enemyIsKiting && !isEarlyGame &&
                            (creep.id.hashCode() % 3 == 0)  // ~1/3 of creeps flank

                    // Get targetable enemies: prioritize threats (attackers/ranged), but include healers if no threats
                    val targetableEnemies = WorldState.getActiveThreats().ifEmpty {
                        // No combat threats left - target healers or any remaining enemies
                        enemyCreeps
                    }
                    // Find closest enemy to FLAG for anti-sneak priority (includes all enemies, not just threats)
                    val closestEnemyToFlag =
                        targetableEnemies.minByOrNull { it.creep.getRangeTo(WorldState.mySpawnFlag.flag) }
                    val enemyDistToFlag = closestEnemyToFlag?.creep?.getRangeTo(WorldState.mySpawnFlag.flag) ?: 999

                    // Priority: intercept anyone sneaking to flag
                    val target = if (closestEnemyToFlag != null && enemyDistToFlag <= 6) {
                        closestEnemyToFlag.creep  // Anti-sneak priority
                    } else {
                        myClosestEnemy  // Otherwise target closest to self
                    }

                    if (target != null) {
                        val distToTarget = creep.getRangeTo(target)

                        // If flanking to encircle kiter, move to cut off their escape route
                        if (shouldFlank && kitingEnemies.isNotEmpty()) {
                            val kiter = kitingEnemies.minByOrNull { creep.getRangeTo(it.creep) }?.creep
                            if (kiter != null) {
                                // Move to position behind the kiter (opposite side from our spawn)
                                // Calculate direction from spawn to kiter, and move further in that direction
                                val dx = kiter.x - WorldState.mySpawnFlag.flag.x
                                val dy = kiter.y - WorldState.mySpawnFlag.flag.y
                                val dist = kotlin.math.sqrt((dx * dx + dy * dy).toDouble())
                                if (dist > 0) {
                                    // Normalize and add offset behind the kiter (3 tiles further)
                                    val offsetX = (dx / dist * 3).toInt()
                                    val offsetY = (dy / dist * 3).toInt()
                                    val flankX = (kiter.x + offsetX).coerceIn(1, 98)
                                    val flankY = (kiter.y + offsetY).coerceIn(1, 98)

                                    // Create target position and check if it's valid terrain
                                    val flankPos: Position = jso { x = flankX; y = flankY }
                                    val terrain = getTerrainAt(flankPos)

                                    if (terrain != TERRAIN_WALL) {
                                        // Use pathfinding to find a valid route
                                        val path = creep.findPathTo(flankPos)
                                        if (path.isNotEmpty()) {
                                            // Move along the path
                                            val nextStep = path[0]
                                            val moveDir = getDirection(nextStep.x - creep.x, nextStep.y - creep.y)
                                            creep.move(moveDir)
                                            return@runSquadMember
                                        }
                                    }
                                    // Fallback: if path not found, just move toward kiter directly
                                    creep.moveTo(kiter)
                                    return@runSquadMember
                                }
                            }
                        }

                        when {
                            isAttacker -> {
                                // Move to attack, but don't stray too far from base
                                if (distToTarget > 1 && distanceToBase < 12) creep.moveTo(target)
                                else if (distanceToBase > 12) creep.moveTo(WorldState.mySpawnFlag.flag)
                            }
                            isRanged -> {
                                // Stay at range 3, retreat if too close or too far from base
                                if (distToTarget > 3 && distanceToBase < 10) creep.moveTo(target)
                                else if (distToTarget < 2 || distanceToBase > 10) creep.moveTo(WorldState.mySpawnFlag.flag)
                            }
                            isHealer -> {
                                // PRIORITY: Move to damaged allies for DIRECT heal
                                val damagedAlly = WorldState.getMyDamagedCreeps()
                                    .minByOrNull { creep.getRangeTo(it.creep) }?.creep

                                if (damagedAlly != null) {
                                    val distToAlly = creep.getRangeTo(damagedAlly)
                                    if (distToAlly <= 1) {
                                        creep.heal(damagedAlly)  // Direct heal
                                    } else if (distToAlly <= 3) {
                                        creep.rangedHeal(damagedAlly)
                                        creep.moveTo(damagedAlly)  // Get closer for direct heal
                                    } else {
                                        creep.moveTo(damagedAlly)  // Move to healing range
                                    }
                                } else if (creep.hits < creep.hitsMax) {
                                    creep.heal(creep)
                                } else {
                                    // No one damaged - follow nearest fighter
                                    val nearbyFighter =
                                        WorldState.getMyActiveCombat().minByOrNull { creep.getRangeTo(it.creep) }?.creep

                                    if (nearbyFighter != null && creep.getRangeTo(nearbyFighter) > 2) {
                                        creep.moveTo(nearbyFighter)
                                    } else if (distanceToBase > 8) {
                                        creep.moveTo(WorldState.mySpawnFlag.flag)
                                    }
                                }
                            }
                        }
                    } else {
                        // No enemies at all - push forward to capture flags or return to base
                        val targetFlag = WorldState.neutralFlags.firstOrNull()?.flag
                            ?: WorldState.enemyFlags.firstOrNull()?.flag

                        if (targetFlag != null) {
                            creep.moveTo(targetFlag)
                        } else if (distanceToBase > 3) {
                            creep.moveTo(WorldState.mySpawnFlag.flag)
                        }
                    }
                }

                Phase.INTERCEPT -> {
                    // Intercept flankers or neutral cappers
                    doAttackActions()
                    doHealActions()

                    // Priority: enemies going for neutral flags (prevent flag ping-pong)
                    val neutralCappers = WorldState.getEnemiesGoingNeutral()
                    val flankers = WorldState.getEnemiesFlanking()

                    // If enemies are going for neutrals, EVERYONE intercepts (not just squad 2)
                    val hasNeutralThreat = neutralCappers.isNotEmpty()

                    // Find the intercept target - prioritize neutral cappers
                    val interceptTarget = neutralCappers.minByOrNull { creep.getRangeTo(it.creep) }?.creep
                        ?: flankers.minByOrNull { creep.getRangeTo(it.creep) }?.creep

                    if (interceptTarget != null) {
                        val distToIntercept = creep.getRangeTo(interceptTarget)

                        // If neutral threat, all combat creeps intercept
                        // If just flanking, only squad 2 intercepts
                        val shouldIntercept = hasNeutralThreat || !isSquad1

                        if (shouldIntercept) {
                            when {
                                isAttacker && distToIntercept > 1 -> creep.moveTo(interceptTarget)
                                isRanged && distToIntercept > 3 -> creep.moveTo(interceptTarget)
                                isHealer -> {
                                    // Healers follow nearest fighter going to intercept
                                    val nearestFighter =
                                        WorldState.getMyActiveCombat().minByOrNull { creep.getRangeTo(it.creep) }?.creep
                                    if (nearestFighter != null && creep.getRangeTo(nearestFighter) > 2) {
                                        creep.moveTo(nearestFighter)
                                    }
                                }
                            }
                        } else {
                            // Squad 1 stays at spawn during flanker intercept
                            if (distanceToBase > 5) creep.moveTo(WorldState.mySpawnFlag.flag)
                        }
                    } else {
                        // No target - return to spawn
                        if (distanceToBase > 5) creep.moveTo(WorldState.mySpawnFlag.flag)
                    }
                }

                Phase.DEFEND -> {
                    // SPREAD OUT DEFENSE - each creep covers their own angle
                    // Key: attackers intercept THEIR closest enemy, not all go to same target

                    // Find damaged allies for healing
                    val damagedAlly = WorldState.getMyDamagedCreeps().minByOrNull { creep.getRangeTo(it.creep) }?.creep

                    // Find closest enemy to FLAG for anti-sneak check
                    val closestEnemyToFlag = WorldState.getActiveThreats()
                        .minByOrNull { it.creep.getRangeTo(WorldState.mySpawnFlag.flag) }?.creep
                    val enemyDistToFlag = closestEnemyToFlag?.getRangeTo(WorldState.mySpawnFlag.flag) ?: 999

                    when {
                        isHealer -> {
                            // HEALERS: Actively move to damaged allies for DIRECT heal
                            if (damagedAlly != null) {
                                val distToAlly = creep.getRangeTo(damagedAlly)
                                if (distToAlly <= 1) {
                                    creep.heal(damagedAlly)  // Direct heal (12 HP)
                                } else if (distToAlly <= 3) {
                                    creep.rangedHeal(damagedAlly)  // Ranged heal (4 HP)
                                    // Move closer for direct heal next tick
                                    creep.moveTo(damagedAlly)
                                } else {
                                    // Too far, move to ally
                                    creep.moveTo(damagedAlly)
                                }
                            } else if (creep.hits < creep.hitsMax) {
                                creep.heal(creep)  // Self heal
                            } else {
                                // No one damaged - position near fighters
                                val nearestFighter = WorldState.getMyActiveCombat()
                                    .minByOrNull { creep.getRangeTo(it.creep) }?.creep
                                if (nearestFighter != null && creep.getRangeTo(nearestFighter) > 2) {
                                    creep.moveTo(nearestFighter)
                                } else if (distanceToBase > 4) {
                                    creep.moveTo(WorldState.mySpawnFlag.flag)
                                }
                            }
                        }

                        isAttacker -> {
                            // ATTACKERS: Intercept THEIR closest enemy (spreads them out)
                            // BUT don't chase too far from spawn!
                            val maxChaseDistance = 8  // Don't go further than this from spawn
                            if (distanceToBase > maxChaseDistance) {
                                creepDefenderState[creep] = CreepState(true)
                            } else if (distanceToBase < 6) {
                                creepDefenderState[creep] = CreepState(false)
                            }

                            doAttackActions()

                            if (creepDefenderState[creep]?.shouldMoveBackToSpawn == true) {
                                // TOO FAR - return to spawn immediately
                                creep.moveTo(WorldState.mySpawnFlag.flag)
                            } else if (myClosestEnemy != null && distToMyEnemy <= 8) {
                                // Enemy nearby and we're not too far - intercept them
                                if (distToMyEnemy > 1) {
                                    creep.moveTo(myClosestEnemy)
                                }
                            } else if (enemyDistToFlag <= 10 && closestEnemyToFlag != null) {
                                // Enemy approaching flag - move to intercept
                                creep.moveTo(closestEnemyToFlag)
                            } else {
                                // No enemies nearby - hold position at outer ring
                                if (distanceToBase > 6) creep.moveTo(WorldState.mySpawnFlag.flag)
                            }
                        }

                        isRanged -> {
                            // RANGED: Stay at range 3, target closest enemy
                            // Also don't chase too far
                            val maxRangedDistance = 8
                            if (distanceToBase > maxRangedDistance) {
                                creepDefenderState[creep] = CreepState(true)
                            } else if (distanceToBase < 5) {
                                creepDefenderState[creep] = CreepState(false)
                            }

                            doAttackActions()

                            if (creepDefenderState[creep]?.shouldMoveBackToSpawn == true) {
                                // Too far - return to spawn
                                creep.moveTo(WorldState.mySpawnFlag.flag)
                            } else if (myClosestEnemy != null && distToMyEnemy <= 10) {
                                // Enemy nearby
                                if (distToMyEnemy > 3) {
                                    creep.moveTo(myClosestEnemy)  // Get in range
                                } else if (distToMyEnemy < 2) {
                                    creep.moveTo(WorldState.mySpawnFlag.flag)  // Too close, back up
                                }
                            } else if (distanceToBase > 5) {
                                creep.moveTo(WorldState.mySpawnFlag.flag)
                            }
                        }

                        else -> {
                            if (distanceToBase > 4) creep.moveTo(WorldState.mySpawnFlag.flag)
                        }
                    }
                }
            }
        }

        // Run each squad
        squad1.forEach { runSquadMember(it, squad1Target, squad1, true) }
        squad2.forEach { runSquadMember(it, squad2Target, squad2, false) }

        // 3. Run Towers
        for (tower in WorldState.getMyTowers()) {
            TowerUtils.runTower(tower, enemyCreeps, WorldState.getMyDamagedCreeps())
        }
    }
}
