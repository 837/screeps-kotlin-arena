package season2.ctf

import screeps.api.*
import screeps.api.structures.*

/**
 * Tracks the state of all entities in the world and analyzes enemy behavior.
 */
object WorldState {

    // === BODY PART HEALTH TRACKING ===
    data class BodyPartStatus(
        val totalParts: Int,          // Total number of this body part type
        val functionalParts: Int,     // Parts with hits > 0 (can still function)
        val totalHits: Int,           // Sum of all hits on these parts
        val maxHits: Int              // Max possible hits (parts * 100)
    ) {
        val isDisabled: Boolean get() = functionalParts == 0
        val efficiency: Double get() = if (totalParts > 0) functionalParts.toDouble() / totalParts else 0.0
    }

    // === INDIVIDUAL CREEP BEHAVIOR ===
    enum class CreepBehavior {
        UNKNOWN,
        RUSHING_DIRECT,         // Moving straight toward our spawn through middle
        RUSHING_FLANK,          // Moving toward our spawn from the side
        MOVING_TO_NEUTRAL_1,    // Going for first neutral flag
        MOVING_TO_NEUTRAL_2,    // Going for second neutral flag
        ATTACKING,              // In combat range and attacking
        HEALING,                // Healing allies
        RETREATING,             // Moving away/back to their base
        DEFENDING,              // Staying near their spawn
        KITING,                 // Moving away while staying in attack range (hit and run)
        IDLE                    // Not moving
    }

    // === ENHANCED CREEP INFO ===
    data class CreepInfo(
        val creep: Creep,
        val id: String,
        val x: Int,
        val y: Int,
        val isMy: Boolean,
        val hits: Int,
        val hitsMax: Int,
        // Body part status (tracks FUNCTIONAL parts)
        val attackStatus: BodyPartStatus,
        val rangedStatus: BodyPartStatus,
        val healStatus: BodyPartStatus,
        val carryStatus: BodyPartStatus,
        val moveStatus: BodyPartStatus,
        val toughStatus: BodyPartStatus,
        // Derived combat ability
        val canAttack: Boolean,         // Has functional ATTACK parts
        val canRangedAttack: Boolean,   // Has functional RANGED_ATTACK parts
        val canHeal: Boolean,           // Has functional HEAL parts
        val canMove: Boolean,           // Has functional MOVE parts
        val canCarry: Boolean,           // Has functional CARRY parts
        // Behavior (for enemies)
        var behavior: CreepBehavior = CreepBehavior.UNKNOWN,
        var movementVector: Pair<Int, Int> = 0 to 0
    ) {
        // Threat level considers only FUNCTIONAL attack parts
        val threatLevel: Int get() = (attackStatus.functionalParts * 30) + (rangedStatus.functionalParts * 10)
        val healPower: Int get() = healStatus.functionalParts * 12
        val isDisabled: Boolean get() = !canAttack && !canRangedAttack && !canHeal
    }

    // === FLAG TRACKING (multiple flags possible) ===
    data class FlagInfo(
        val flag: Flag,
        val x: Int,
        val y: Int,
        val owner: Boolean?,  // true = mine, false = enemy, null = neutral
        val isSpawn: Boolean  // Is this the original spawn flag?
    )

    data class TowerInfo(
        val tower: StructureTower,
        val x: Int,
        val y: Int,
        val isMy: Boolean,
        val energy: Int,
        val cooldown: Int
    )

    // === CURRENT STATE ===
    var myCreeps: List<CreepInfo> = emptyList()
    var enemyCreeps: List<CreepInfo> = emptyList()
    var flags: List<FlagInfo> = emptyList()
    var towers: List<TowerInfo> = emptyList()
    var containers: List<StructureContainer> = emptyList()

    // === FLAG CATEGORIES ===
    var mySpawnFlag: FlagInfo = getObjectsByPrototype(Flag::class).first { it.my == true }
        .let { flag -> FlagInfo(flag, flag.x, flag.y, flag.my, true) }           // Our original spawn (most important!)
    var myFlags: List<FlagInfo> = emptyList()   // ALL flags we own (including spawn)
    var myCapturedFlags: List<FlagInfo> = emptyList()  // Flags we captured (excluding spawn)
    var enemySpawnFlag: FlagInfo = getObjectsByPrototype(Flag::class).first { it.my == false }
        .let { flag -> FlagInfo(flag, flag.x, flag.y, flag.my, true) }             // Enemy's spawn flag
    var enemyFlags: List<FlagInfo> = emptyList() // ALL enemy flags
    var neutralFlags: List<FlagInfo> = emptyList()

    // === ENEMY TRACKING ===
    private var lastEnemyPositions: Map<String, Pair<Int, Int>> = emptyMap()
    private var lastEnemyTargets: Map<String, String?> = emptyMap()  // Track who each enemy attacked

    // === KITING DETECTION ===
    // Track consecutive ticks of kiting behavior per enemy
    private var kitingTickCount: MutableMap<String, Int> = mutableMapOf()
    private const val KITING_THRESHOLD = 3  // Ticks of kiting before we consider it "strong kiting"
    var isEnemyKitingHard: Boolean = false  // True if enemy team is doing sustained kiting

    // === ENEMY STRATEGY ===
    enum class EnemyStrategy {
        UNKNOWN,
        RUSHING,           // All enemies moving toward our flag
        DEFENDING,         // Enemies staying near their flag
        SPLIT_ATTACK,      // Two groups attacking from different sides
        FLANKING,          // Some enemies going around
        RETREATING,        // Enemies moving away
        PICKING_OFF        // Targeting isolated creeps
    }

    var detectedEnemyStrategy: EnemyStrategy = EnemyStrategy.UNKNOWN
    var enemySquadCount: Int = 1
    var enemySquadCenters: List<Pair<Int, Int>> = emptyList()
    var enemySquads: List<List<CreepInfo>> = emptyList()

    // === STRATEGY STABILIZATION ===
    // Prevents rapid switching of detected enemy strategy
    private var strategyEnteredTick: Int = 0
    private const val MIN_STRATEGY_DURATION = 20  // Stay with a strategy for at least 20 ticks

    // === GAME STATE ===
    var currentTick: Int = 0
    var myFlagCount: Int = 0
    var enemyFlagCount: Int = 0

    // === UPDATE (call each tick) ===
    fun update() {
        currentTick = getTicks()

        // Get all creeps with detailed body part analysis
        val allCreeps = getObjectsByPrototype(Creep::class)
        myCreeps = allCreeps.filter { it.my }.map { toCreepInfo(it, true) }
        enemyCreeps = allCreeps.filter { !it.my }.map { toCreepInfo(it, false) }

        // Track enemy movement and update behavior
        updateEnemyBehavior()

        // Get all flags - determine spawn flags by position (usually corners)
        val allFlags = getObjectsByPrototype(Flag::class)
        flags = allFlags.map { flag ->
            // Spawn flags are typically the ones owned at game start
            // We identify them as the first owned flag we see for each side
            FlagInfo(flag, flag.x, flag.y, flag.my, flag.id == mySpawnFlag.flag.id)
        }

        // Categorize flags
        myFlags = flags.filter { it.owner == true }
        myCapturedFlags = myFlags.filter { !it.isSpawn }
        enemyFlags = flags.filter { it.owner == false }
        neutralFlags = flags.filter { it.owner == null }

        myFlagCount = myFlags.size
        enemyFlagCount = enemyFlags.size

        // Get towers
        val allTowers = getObjectsByPrototype(StructureTower::class)
        towers = allTowers.map { tower ->
            TowerInfo(
                tower, tower.x, tower.y,
                tower.my == true,
                tower.store[RESOURCE_ENERGY] ?: 0,
                tower.cooldown
            )
        }

        // Get containers
        containers = getObjectsByPrototype(StructureContainer::class).toList()

        // Analyze enemy strategy
        detectEnemySquads()
        analyzeEnemyStrategy()
    }

    private fun isSpawnFlag(flag: Flag, allFlags: Array<Flag>): Boolean {
        // Spawn flags are typically in corners or edges
        // Heuristic: the flag furthest from center for each team
        val centerX = 50
        val centerY = 50
        val distFromCenter = kotlin.math.abs(flag.x - centerX) + kotlin.math.abs(flag.y - centerY)

        val sameOwnerFlags = allFlags.filter { it.my == flag.my }
        val maxDist = sameOwnerFlags.maxOfOrNull {
            kotlin.math.abs(it.x - centerX) + kotlin.math.abs(it.y - centerY)
        } ?: 0

        return distFromCenter >= maxDist - 5  // Within 5 tiles of furthest = spawn
    }

    private fun toCreepInfo(creep: Creep, isMy: Boolean): CreepInfo {
        // Analyze each body part type
        fun analyzeBodyPart(type: BodyPartConstant): BodyPartStatus {
            val parts = creep.body.filter { it.type == type }
            val functional = parts.count { it.hits > 0 }
            val totalHits = parts.sumOf { it.hits }
            val maxHits = parts.size * 100
            return BodyPartStatus(parts.size, functional, totalHits, maxHits)
        }

        val attackStatus = analyzeBodyPart(ATTACK)
        val rangedStatus = analyzeBodyPart(RANGED_ATTACK)
        val healStatus = analyzeBodyPart(HEAL)
        val carryStatus = analyzeBodyPart(CARRY)
        val moveStatus = analyzeBodyPart(MOVE)
        val toughStatus = analyzeBodyPart(TOUGH)

        return CreepInfo(
            creep = creep,
            id = creep.id,
            x = creep.x,
            y = creep.y,
            isMy = isMy,
            hits = creep.hits,
            hitsMax = creep.hitsMax,
            attackStatus = attackStatus,
            rangedStatus = rangedStatus,
            healStatus = healStatus,
            carryStatus = carryStatus,
            moveStatus = moveStatus,
            toughStatus = toughStatus,
            canAttack = attackStatus.functionalParts > 0,
            canRangedAttack = rangedStatus.functionalParts > 0,
            canHeal = healStatus.functionalParts > 0,
            canMove = moveStatus.functionalParts > 0,
            canCarry = carryStatus.functionalParts > 0
        )
    }

    private fun updateEnemyBehavior() {
        val currentPositions = enemyCreeps.associate { it.id to (it.x to it.y) }

        for (enemy in enemyCreeps) {
            // Calculate movement vector
            val lastPos = lastEnemyPositions[enemy.id]
            val moveVec = if (lastPos != null) {
                (enemy.x - lastPos.first) to (enemy.y - lastPos.second)
            } else {
                0 to 0
            }
            enemy.movementVector = moveVec

            // Determine behavior based on movement and position
            enemy.behavior = determineCreepBehavior(enemy, moveVec)

            // Track kiting behavior
            if (enemy.behavior == CreepBehavior.KITING) {
                kitingTickCount[enemy.id] = (kitingTickCount[enemy.id] ?: 0) + 1
            } else {
                // Reset kiting counter if not kiting (with some tolerance)
                val currentCount = kitingTickCount[enemy.id] ?: 0
                if (currentCount > 0) {
                    kitingTickCount[enemy.id] = maxOf(0, currentCount - 1)
                }
            }
        }

        // Clean up old entries for dead enemies
        kitingTickCount.keys.retainAll(enemyCreeps.map { it.id }.toSet())

        // Determine if enemy team is doing hard kiting
        val totalKitingTicks = kitingTickCount.values.sum()
        val kitingEnemyCount = kitingTickCount.count { it.value >= KITING_THRESHOLD }
        isEnemyKitingHard = kitingEnemyCount >= 2 || totalKitingTicks >= KITING_THRESHOLD * 2

        lastEnemyPositions = currentPositions
    }

    private fun determineCreepBehavior(enemy: CreepInfo, moveVec: Pair<Int, Int>): CreepBehavior {
        val mySpawn = mySpawnFlag ?: return CreepBehavior.UNKNOWN
        val enemySpawn = enemySpawnFlag

        // Find closest of our creeps to this enemy
        val closestMyCreep = myCreeps.minByOrNull {
            kotlin.math.abs(it.x - enemy.x) + kotlin.math.abs(it.y - enemy.y)
        }
        val distToClosestMyCreep = closestMyCreep?.let {
            kotlin.math.abs(it.x - enemy.x) + kotlin.math.abs(it.y - enemy.y)
        } ?: 999

        // Check if idle or in combat
        if (moveVec.first == 0 && moveVec.second == 0) {
            val nearMyCreeps = myCreeps.any {
                kotlin.math.abs(it.x - enemy.x) + kotlin.math.abs(it.y - enemy.y) <= 3
            }
            if (nearMyCreeps) return CreepBehavior.ATTACKING

            // Check if defending (near their spawn and not moving)
            if (enemySpawn != null) {
                val distToEnemySpawn = kotlin.math.abs(enemy.x - enemySpawn.x) + kotlin.math.abs(enemy.y - enemySpawn.y)
                if (distToEnemySpawn <= 10) return CreepBehavior.DEFENDING
            }
            return CreepBehavior.IDLE
        }

        // === KITING DETECTION ===
        // Enemy is kiting if: within attack range, moving away from our closest creep, and can ranged attack
        if (closestMyCreep != null && distToClosestMyCreep <= 5 && enemy.canRangedAttack) {
            val dxFromMyCreep = enemy.x - closestMyCreep.x
            val dyFromMyCreep = enemy.y - closestMyCreep.y
            // Check if moving away from our creep (same direction as the vector from our creep to enemy)
            val movingAwayFromMyCreep = (moveVec.first * dxFromMyCreep > 0) || (moveVec.second * dyFromMyCreep > 0)

            if (movingAwayFromMyCreep && distToClosestMyCreep in 2..4) {
                // Enemy is in ranged attack range and moving away = kiting
                return CreepBehavior.KITING
            }
        }

        // Calculate distances and directions
        val distToMySpawn = kotlin.math.abs(enemy.x - mySpawn.x) + kotlin.math.abs(enemy.y - mySpawn.y)
        val dxToMySpawn = mySpawn.x - enemy.x
        val dyToMySpawn = mySpawn.y - enemy.y
        val movingTowardMySpawn = (moveVec.first * dxToMySpawn > 0) || (moveVec.second * dyToMySpawn > 0)
        val movingAwayFromMySpawn = (moveVec.first * dxToMySpawn < 0) || (moveVec.second * dyToMySpawn < 0)

        // Check movement toward each neutral flag separately
        val sortedNeutrals = neutralFlags.sortedBy {
            kotlin.math.abs(it.x - 50) + kotlin.math.abs(it.y - 50)  // Sort by distance from center
        }
        val neutral1 = sortedNeutrals.getOrNull(0)
        val neutral2 = sortedNeutrals.getOrNull(1)

        fun isMovingToward(flag: FlagInfo?): Boolean {
            if (flag == null) return false
            val dx = flag.x - enemy.x
            val dy = flag.y - enemy.y
            return (moveVec.first * dx > 0) || (moveVec.second * dy > 0)
        }

        val movingToNeutral1 = isMovingToward(neutral1)
        val movingToNeutral2 = isMovingToward(neutral2)

        // Check if moving through middle (direct approach) vs flanking
        // Middle is roughly x=50 area, flanking is going around edges
        val isInMiddle = enemy.x in 35..65
        val isMovingThroughMiddle = isInMiddle && movingTowardMySpawn

        // Pure healer behavior
        if (enemy.canHeal && !enemy.canAttack && !enemy.canRangedAttack) {
            return CreepBehavior.HEALING
        }

        // Retreating if damaged and moving away
        if (movingAwayFromMySpawn && enemy.hits < enemy.hitsMax / 2) {
            return CreepBehavior.RETREATING
        }

        // Check neutral flag targeting (prioritize closer one)
        if (neutral1 != null && movingToNeutral1) {
            val distToNeutral1 = kotlin.math.abs(enemy.x - neutral1.x) + kotlin.math.abs(enemy.y - neutral1.y)
            if (distToNeutral1 < distToMySpawn) return CreepBehavior.MOVING_TO_NEUTRAL_1
        }
        if (neutral2 != null && movingToNeutral2) {
            val distToNeutral2 = kotlin.math.abs(enemy.x - neutral2.x) + kotlin.math.abs(enemy.y - neutral2.y)
            if (distToNeutral2 < distToMySpawn) return CreepBehavior.MOVING_TO_NEUTRAL_2
        }

        // Rushing toward our spawn
        if (movingTowardMySpawn) {
            return if (isMovingThroughMiddle) CreepBehavior.RUSHING_DIRECT else CreepBehavior.RUSHING_FLANK
        }

        // Moving away but not damaged = retreating/regrouping
        if (movingAwayFromMySpawn) {
            return CreepBehavior.RETREATING
        }

        return CreepBehavior.UNKNOWN
    }

    private fun detectEnemySquads() {
        if (enemyCreeps.size < 2) {
            enemySquadCount = if (enemyCreeps.isEmpty()) 0 else 1
            enemySquads = if (enemyCreeps.isEmpty()) emptyList() else listOf(enemyCreeps)
            enemySquadCenters = enemyCreeps.map { it.x to it.y }
            return
        }

        val visited = mutableSetOf<String>()
        val squads = mutableListOf<List<CreepInfo>>()

        for (enemy in enemyCreeps) {
            if (enemy.id in visited) continue

            val squad = mutableListOf<CreepInfo>()
            val queue = ArrayDeque<CreepInfo>()
            queue.add(enemy)
            visited.add(enemy.id)

            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                squad.add(current)

                for (other in enemyCreeps) {
                    if (other.id in visited) continue
                    val dist = kotlin.math.abs(current.x - other.x) + kotlin.math.abs(current.y - other.y)
                    if (dist <= 8) {
                        visited.add(other.id)
                        queue.add(other)
                    }
                }
            }
            squads.add(squad)
        }

        enemySquadCount = squads.size
        enemySquads = squads
        enemySquadCenters = squads.map { squad ->
            val avgX = squad.map { it.x }.average().toInt()
            val avgY = squad.map { it.y }.average().toInt()
            avgX to avgY
        }
    }

    private fun analyzeEnemyStrategy() {
        if (enemyCreeps.isEmpty() || mySpawnFlag == null) {
            detectedEnemyStrategy = EnemyStrategy.UNKNOWN
            return
        }

        val mySpawn = mySpawnFlag!!
        val enemySpawn = enemySpawnFlag

        // Count behaviors
        val rushingDirect = enemyCreeps.count { it.behavior == CreepBehavior.RUSHING_DIRECT }
        val rushingFlank = enemyCreeps.count { it.behavior == CreepBehavior.RUSHING_FLANK }
        val totalRushing = rushingDirect + rushingFlank
        val defending = enemyCreeps.count { it.behavior == CreepBehavior.DEFENDING }
        val retreating = enemyCreeps.count { it.behavior == CreepBehavior.RETREATING }
        val goingNeutral1 = enemyCreeps.count { it.behavior == CreepBehavior.MOVING_TO_NEUTRAL_1 }
        val goingNeutral2 = enemyCreeps.count { it.behavior == CreepBehavior.MOVING_TO_NEUTRAL_2 }

        // Calculate distances
        val avgDistToMySpawn = enemyCreeps.map {
            kotlin.math.abs(it.x - mySpawn.x) + kotlin.math.abs(it.y - mySpawn.y)
        }.average()

        val avgDistToEnemySpawn = if (enemySpawn != null) {
            enemyCreeps.map {
                kotlin.math.abs(it.x - enemySpawn.x) + kotlin.math.abs(it.y - enemySpawn.y)
            }.average()
        } else 50.0

        // Calculate what strategy we detect
        val newStrategy = when {
            // Split attack: 2+ squads and they're approaching us
            enemySquadCount >= 2 && avgDistToMySpawn < 30 -> EnemyStrategy.SPLIT_ATTACK

            // Rushing: majority moving toward our spawn
            totalRushing > enemyCreeps.size / 2 -> EnemyStrategy.RUSHING

            // Flanking: significant number going around the sides
            rushingFlank > enemyCreeps.size / 3 -> EnemyStrategy.FLANKING

            // Retreating: majority moving away or damaged
            retreating > enemyCreeps.size / 2 -> EnemyStrategy.RETREATING

            // Defending: majority staying near THEIR spawn (not ours!)
            defending > enemyCreeps.size / 2 || avgDistToEnemySpawn < 15 -> EnemyStrategy.DEFENDING

            // Picking off: going for neutral flags
            (goingNeutral1 + goingNeutral2) > enemyCreeps.size / 3 -> EnemyStrategy.PICKING_OFF

            else -> EnemyStrategy.UNKNOWN
        }

        // === STRATEGY STABILIZATION ===
        // Only switch strategy if we've been stable long enough
        val ticksInCurrentStrategy = currentTick - strategyEnteredTick
        if (newStrategy != detectedEnemyStrategy && ticksInCurrentStrategy >= MIN_STRATEGY_DURATION) {
            detectedEnemyStrategy = newStrategy
            strategyEnteredTick = currentTick
        } else if (detectedEnemyStrategy == EnemyStrategy.UNKNOWN) {
            // Always update from UNKNOWN (initial state)
            detectedEnemyStrategy = newStrategy
            strategyEnteredTick = currentTick
        }
    }

    // === UTILITY FUNCTIONS ===

    // --- ENEMY UTILITIES ---
    /** Get enemies that can still deal damage */
    fun getActiveThreats(): List<CreepInfo> = enemyCreeps.filter { it.canAttack || it.canRangedAttack }

    /** Get enemies that are disabled (can't attack) */
    fun getDisabledEnemies(): List<CreepInfo> = enemyCreeps.filter { it.isDisabled }

    /** Get enemies that can still heal */
    fun getActiveHealers(): List<CreepInfo> = enemyCreeps.filter { it.canHeal }

    /** Get total enemy threat level (considers functional parts only) */
    fun getTotalEnemyThreat(): Int = enemyCreeps.sumOf { it.threatLevel }

    /** Get total enemy heal power */
    fun getTotalEnemyHealPower(): Int = enemyCreeps.sumOf { it.healPower }

    // --- OUR CREEP UTILITIES ---
    /** Get our creeps that can deal damage (functional attack parts) */
    fun getMyActiveCombat(): List<CreepInfo> = myCreeps.filter { it.canAttack || it.canRangedAttack }

    /** Get our creeps that are disabled (lost combat ability) */
    fun getMyDisabledCreeps(): List<CreepInfo> = myCreeps.filter { it.isDisabled }

    fun getMyDamagedCreeps(): List<CreepInfo> = myCreeps.filter { it.hits < it.hitsMax }

    /** Get our creeps that can still heal */
    fun getMyActiveHealers(): List<CreepInfo> = myCreeps.filter { it.canHeal }

    /** Get total our threat level (considers functional parts only) */
    fun getTotalMyThreat(): Int = myCreeps.sumOf { it.threatLevel }

    /** Get total our heal power */
    fun getTotalMyHealPower(): Int = myCreeps.sumOf { it.healPower }

    /** Get our attackers (melee) that can still attack */
    fun getMyActiveAttackers(): List<CreepInfo> = myCreeps.filter { it.canAttack }

    /** Get our ranged that can still attack */
    fun getMyActiveRanged(): List<CreepInfo> = myCreeps.filter { it.canRangedAttack }

    /** Get our carriers */
    fun getMyCarriers(): List<CreepInfo> = myCreeps.filter { it.carryStatus.functionalParts > 0 }

    fun getMyTowers(): List<TowerInfo> = towers.filter { it.isMy }

    /** Get enemies near our spawn flag */
    fun getEnemiesNearSpawn(range: Int): List<CreepInfo> {
        val spawn = mySpawnFlag ?: return emptyList()
        return enemyCreeps.filter {
            kotlin.math.abs(it.x - spawn.x) + kotlin.math.abs(it.y - spawn.y) <= range
        }
    }

    /** Get enemies heading toward our spawn (direct or flank) */
    fun getEnemiesRushing(): List<CreepInfo> =
        enemyCreeps.filter { it.behavior == CreepBehavior.RUSHING_DIRECT || it.behavior == CreepBehavior.RUSHING_FLANK }

    /** Get enemies rushing through the middle (direct attack) */
    fun getEnemiesRushingDirect(): List<CreepInfo> =
        enemyCreeps.filter { it.behavior == CreepBehavior.RUSHING_DIRECT }

    /** Get enemies trying to flank (from the sides) */
    fun getEnemiesFlanking(): List<CreepInfo> =
        enemyCreeps.filter { it.behavior == CreepBehavior.RUSHING_FLANK }

    /** Get enemies going for neutral flags */
    fun getEnemiesGoingNeutral(): List<CreepInfo> =
        enemyCreeps.filter { it.behavior == CreepBehavior.MOVING_TO_NEUTRAL_1 || it.behavior == CreepBehavior.MOVING_TO_NEUTRAL_2 }

    /** Get enemies going for specific neutral flag (1 or 2) */
    fun getEnemiesGoingToNeutral(flagNumber: Int): List<CreepInfo> =
        enemyCreeps.filter {
            if (flagNumber == 1) it.behavior == CreepBehavior.MOVING_TO_NEUTRAL_1
            else it.behavior == CreepBehavior.MOVING_TO_NEUTRAL_2
        }

    /** Get enemies that are kiting (hit and run) */
    fun getEnemiesKiting(): List<CreepInfo> =
        enemyCreeps.filter { it.behavior == CreepBehavior.KITING }

    /** Get number of kiting ticks for a specific enemy */
    fun getKitingTickCount(enemyId: String): Int = kitingTickCount[enemyId] ?: 0

    /** Check if a specific enemy is doing sustained kiting */
    fun isEnemySustainedKiting(enemyId: String): Boolean =
        (kitingTickCount[enemyId] ?: 0) >= KITING_THRESHOLD

    // Convenience checks
    fun isEnemyRushing(): Boolean = detectedEnemyStrategy == EnemyStrategy.RUSHING
    fun isEnemySplitAttacking(): Boolean = detectedEnemyStrategy == EnemyStrategy.SPLIT_ATTACK
    fun isEnemyFlanking(): Boolean = detectedEnemyStrategy == EnemyStrategy.FLANKING
    fun isEnemyDefending(): Boolean = detectedEnemyStrategy == EnemyStrategy.DEFENDING

    // Debug
    fun printState() {
        println("=== WORLD STATE (tick $currentTick) ===")
        println("My creeps: ${myCreeps.size}, Enemy creeps: ${enemyCreeps.size}")
        println("Flags - Mine: $myFlagCount (spawn + ${myCapturedFlags.size} captured), Enemy: $enemyFlagCount, Neutral: ${neutralFlags.size}")

        // Our combat strength
        println("--- OUR FORCES ---")
        println("Combat: ${getMyActiveCombat().size} (${getMyActiveAttackers().size} melee, ${getMyActiveRanged().size} ranged)")
        println("Healers: ${getMyActiveHealers().size}, Carriers: ${getMyCarriers().size}")
        println("Threat level: ${getTotalMyThreat()}, Heal power: ${getTotalMyHealPower()}")

        // Enemy combat strength
        println("--- ENEMY FORCES ---")
        println("Combat: ${getActiveThreats().size}, Healers: ${getActiveHealers().size}")
        println("Threat level: ${getTotalEnemyThreat()}, Heal power: ${getTotalEnemyHealPower()}")
        println("Strategy: $detectedEnemyStrategy, Squads: $enemySquadCount")
        println("Disabled: ${getDisabledEnemies().size}")

        // Print individual enemy behaviors
        enemyCreeps.forEach { e ->
            println("  Enemy ${e.id.takeLast(4)}: ${e.behavior}, threat=${e.threatLevel}, canAttack=${e.canAttack}, canHeal=${e.canHeal}")
        }
    }
}
