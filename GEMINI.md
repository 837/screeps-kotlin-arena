# GEMINI.md

Machine-readable project context for LLM continuation.

## PROJECT_META
```
type: kotlin-js-game-ai
game: screeps-arena
mode: season2-ctf
build_system: gradle
build_command: ./gradlew assemble
entry_point: starter/src/jsMain/kotlin/season2/ctf/CaptureTheFlag.kt::loop()
test_method: manual-arena-testing
```

## FILE_STRUCTURE
```
starter/src/jsMain/kotlin/season2/ctf/
├── CaptureTheFlag.kt    # main loop, role assignment, phase logic, squad management
├── WorldState.kt        # singleton state tracker, enemy behavior detection, strategy analysis
├── TowerUtils.kt        # tower targeting, damage/heal calculations
├── MoveUtils.kt         # movement utilities
└── Formation.kt         # pull-chain movement (unused)

types/src/jsMain/kotlin/screeps/api/
├── Creep.kt             # creep class, actions: attack, heal, move, moveTo, pull
├── GameObject.kt        # base class, Position interface, findPathTo, getRangeTo
├── PathFinder.kt        # searchPath, CostMatrix, SearchGoal
├── Utils.kt             # getObjectsByPrototype, findPath, getTerrainAt, getDirection, getTicks
├── Constants.kt         # game constants
└── structures/          # tower, container, wall, etc.
```

## GAME_CONSTANTS
```kotlin
// Combat
ATTACK_POWER = 30          // per ATTACK part, range 1
RANGED_ATTACK_POWER = 10   // per RANGED_ATTACK part, range 1-3
HEAL_POWER = 12            // per HEAL part, range 1
RANGED_HEAL_POWER = 4      // per HEAL part, range 1-3

// Tower (cooldown 10 ticks)
TOWER_RANGE = 20
TOWER_POWER_ATTACK = 1000  // at range 1
TOWER_POWER_HEAL = 600     // at range 1
TOWER_FALLOFF_ATTACK = 50  // per tile beyond range 1
TOWER_FALLOFF_HEAL = 30    // per tile beyond range 1

// Body parts
BODYPART_HITS = 100
BODY_TYPES = [MOVE, ATTACK, RANGED_ATTACK, HEAL, CARRY, WORK, TOUGH]

// Terrain
TERRAIN_PLAIN = 0
TERRAIN_WALL = 1
TERRAIN_SWAMP = 2

// Directions
TOP = 1, TOP_RIGHT = 2, RIGHT = 3, BOTTOM_RIGHT = 4
BOTTOM = 5, BOTTOM_LEFT = 6, LEFT = 7, TOP_LEFT = 8

// Game
TICKS_PER_GAME = 2000
MAP_SIZE = 100x100
```

## CTF_UNIT_COMPOSITION
```
total_creeps = 14
attackers = 4   # ATTACK + MOVE + TOUGH
ranged = 4      # RANGED_ATTACK + MOVE
healers = 4     # HEAL + MOVE
carriers = 2    # CARRY + MOVE
```

## WORLDSTATE_SCHEMA
```kotlin
object WorldState {
    // Updated each tick via update()
    var myCreeps: List<CreepInfo>
    var enemyCreeps: List<CreepInfo>
    var towers: List<TowerInfo>
    var flags: List<FlagInfo>
    var containers: List<StructureContainer>

    // Flag categories
    var mySpawnFlag: FlagInfo        // our spawn flag (critical)
    var enemySpawnFlag: FlagInfo     // enemy spawn flag
    var myFlags: List<FlagInfo>      // all our flags
    var myCapturedFlags: List<FlagInfo>  // captured neutrals
    var enemyFlags: List<FlagInfo>
    var neutralFlags: List<FlagInfo>

    // Enemy analysis
    var detectedEnemyStrategy: EnemyStrategy
    var enemySquadCount: Int
    var enemySquadCenters: List<Pair<Int,Int>>
    var enemySquads: List<List<CreepInfo>>
    var isEnemyKitingHard: Boolean

    // Kiting tracking
    private var kitingTickCount: MutableMap<String, Int>
    private const val KITING_THRESHOLD = 3
}

data class CreepInfo(
    val creep: Creep,
    val id: String,
    val x: Int, val y: Int,
    val isMy: Boolean,
    val hits: Int, val hitsMax: Int,
    val attackStatus: BodyPartStatus,
    val rangedStatus: BodyPartStatus,
    val healStatus: BodyPartStatus,
    val carryStatus: BodyPartStatus,
    val moveStatus: BodyPartStatus,
    val toughStatus: BodyPartStatus,
    val canAttack: Boolean,      // attackStatus.functionalParts > 0
    val canRangedAttack: Boolean,
    val canHeal: Boolean,
    val canMove: Boolean,
    val canCarry: Boolean,
    var behavior: CreepBehavior,
    var movementVector: Pair<Int, Int>
) {
    val threatLevel: Int = attackStatus.functionalParts * 30 + rangedStatus.functionalParts * 10
    val healPower: Int = healStatus.functionalParts * 12
    val isDisabled: Boolean = !canAttack && !canRangedAttack && !canHeal
}

enum class CreepBehavior {
    UNKNOWN, RUSHING_DIRECT, RUSHING_FLANK,
    MOVING_TO_NEUTRAL_1, MOVING_TO_NEUTRAL_2,
    ATTACKING, HEALING, RETREATING, DEFENDING,
    KITING, IDLE
}

enum class EnemyStrategy {
    UNKNOWN, RUSHING, DEFENDING, SPLIT_ATTACK,
    FLANKING, RETREATING, PICKING_OFF
}
```

## CAPTURETHEFLAG_SCHEMA
```kotlin
class CaptureTheFlag {
    // Phase stabilization
    var committedPhase: Phase = Phase.DEFEND
    var phaseEnteredTick: Int = 0
    val MIN_PHASE_DURATION = 30

    // Creep state tracking (for hysteresis)
    val creepDefenderState: MutableMap<Creep, CreepState>

    enum class Phase { DEFEND, ENGAGE, PUSH, INTERCEPT }
    enum class SquadConfig { ALL_SQUAD1, BALANCED_SPLIT, MAIN_PLUS_INTERCEPT }
}
```

## ROLE_ASSIGNMENT_ORDER
```
1. Sort all creeps by ID (prevents jittering)
2. allHealers = getMyActiveHealers().sortedBy { it.id }
3. allAttackers = getMyActiveAttackers().sortedBy { it.id }
4. allRanged = getMyActiveRanged().sortedBy { it.id }
5. allCarriers = myCreeps.filter { it.canCarry }.sortedBy { it.id }
6. flagGuard = allHealers.removeFirstOrNull() ?: allRanged.removeFirstOrNull() ?: allAttackers.removeFirstOrNull()
7. Remove flagGuard from ALL lists (prevent duplicate assignment)
8. spawnCarrier = allCarriers.removeAt(0) if tower and container exist
9. Remove spawnCarrier from ALL lists
10. secondCarrier = allCarriers.removeAt(0)
11. Remove secondCarrier from ALL lists
12. supportHealers = allHealers.toList()
13. rangedUnits = allRanged.toList()
14. attackerUnits = allAttackers.toList()
15. allCombatCreeps = attackerUnits + rangedUnits + supportHealers
```

## PHASE_DECISION_LOGIC
```
isEarlyGame = currentTick < 500

desiredPhase = when {
    sneakingEnemy != null -> ENGAGE  // critical, immediate
    isEarlyGame && enemyDefending && tick > 200 -> PUSH
    isEarlyGame -> if (enemyVeryClose) ENGAGE else DEFEND
    enemiesNearSpawn > 0 -> based on advantage calculation
    enemyWeakened && noEnemiesNear -> PUSH
    enemyDefending -> PUSH
    enemyFlanking && strongForce -> INTERCEPT
    enemiesGoingNeutral -> INTERCEPT
    else -> DEFEND
}

// Only switch if MIN_PHASE_DURATION elapsed (unless critical)
currentPhase = if (isCritical) {
    switchPhase(ENGAGE)
} else if (desiredPhase != committedPhase && ticksInPhase >= MIN_PHASE_DURATION) {
    switchPhase(desiredPhase)
} else {
    committedPhase
}
```

## SQUAD_CONFIG_DECISION
```
squadConfig = when {
    isEarlyGame -> ALL_SQUAD1
    enemySquadCount >= 2 && enemySplitAttack -> BALANCED_SPLIT
    enemyFlanking -> MAIN_PLUS_INTERCEPT
    enemyRushing -> ALL_SQUAD1
    enemyDefending -> ALL_SQUAD1
    else -> BALANCED_SPLIT
}
```

## ENGAGE_PHASE_BEHAVIOR
```
1. doAttackActions() - attack if enemy in range
2. doHealActions() - heal damaged allies or self
3. Anti-kiting check:
   - Early game + kiting -> return to spawn
   - Late game + kiting -> 1/3 creeps flank (by id.hashCode % 3)
4. Target selection:
   - Priority: enemies within 6 tiles of flag (anti-sneak)
   - Fallback: closest enemy to self
5. Movement by role:
   - Attacker: chase if dist > 1 && distToBase < 12, else return
   - Ranged: maintain range 3, retreat if too close or far from base
   - Healer: move to damaged allies for direct heal, follow fighters
6. No target fallback: push to flags or return to base
```

## DEFEND_PHASE_BEHAVIOR
```
1. Healers: move to damaged allies, direct heal priority
2. Attackers:
   - maxChaseDistance = 8
   - Use hysteresis (creepDefenderState) to prevent oscillation
   - Return if too far, chase if enemy < 8 tiles
3. Ranged:
   - maxRangedDistance = 8
   - Maintain range 3, retreat if too close
```

## PUSH_PHASE_BEHAVIOR
```
1. Check enemiesNearSpawn (within 50 tiles)
2. If enemies near spawn: fight them first
   - Attackers/ranged move to engage
   - Healers follow fighters
3. Else: push to flags
   - Target: neutralFlags.firstOrNull() ?: enemyFlags.firstOrNull()
   - Fight enemies on the way if close
```

## ANTI_KITING_FLANK_PATHFINDING
```kotlin
if (shouldFlank && kitingEnemies.isNotEmpty()) {
    val kiter = kitingEnemies.minByOrNull { creep.getRangeTo(it.creep) }?.creep
    if (kiter != null) {
        // Calculate flank position behind kiter
        val dx = kiter.x - mySpawnFlag.x
        val dy = kiter.y - mySpawnFlag.y
        val dist = sqrt((dx*dx + dy*dy).toDouble())
        val flankX = (kiter.x + (dx/dist * 3).toInt()).coerceIn(1, 98)
        val flankY = (kiter.y + (dy/dist * 3).toInt()).coerceIn(1, 98)

        val flankPos: Position = jso { x = flankX; y = flankY }
        val terrain = getTerrainAt(flankPos)

        if (terrain != TERRAIN_WALL) {
            val path = creep.findPathTo(flankPos)
            if (path.isNotEmpty()) {
                val nextStep = path[0]
                val moveDir = getDirection(nextStep.x - creep.x, nextStep.y - creep.y)
                creep.move(moveDir)
            }
        }
    }
}
```

## TOWER_TARGETING
```kotlin
fun runTower(tower: TowerInfo, enemies: List<CreepInfo>, allies: List<CreepInfo>) {
    if (tower.energy <= 0 || tower.cooldown > 0) return

    // 1. Attack enemies (priority)
    val target = enemies
        .filter { tower.tower.getRangeTo(it.creep) <= 20 }
        .maxByOrNull { enemy ->
            val dist = tower.tower.getRangeTo(enemy.creep)
            val effectiveDamage = max(0, 1000 - max(0, dist - 1) * 50)
            val healerBonus = if (enemy.canHeal) 100 else 0
            effectiveDamage + healerBonus + enemy.threatLevel
        }

    if (target != null) {
        tower.tower.attack(target.creep)
        return
    }

    // 2. Heal allies
    val healTarget = allies
        .filter { tower.tower.getRangeTo(it.creep) <= 20 }
        .maxByOrNull { ally ->
            val missingHits = ally.hitsMax - ally.hits
            val dist = tower.tower.getRangeTo(ally.creep)
            val effectiveHeal = max(0, 600 - max(0, dist - 1) * 30)
            min(missingHits, effectiveHeal)
        }

    if (healTarget != null) {
        tower.tower.heal(healTarget.creep)
    }
}
```

## API_QUICK_REFERENCE
```kotlin
// Creep methods
creep.attack(target: GameObject): ScreepsReturnCode
creep.rangedAttack(target: GameObject): ScreepsReturnCode
creep.rangedMassAttack(): ScreepsReturnCode
creep.heal(target: Creep): ScreepsReturnCode
creep.rangedHeal(target: Creep): ScreepsReturnCode
creep.move(direction: Direction): ScreepsReturnCode
creep.moveTo(target: Position, options: FindPathOptions?): ScreepsReturnCode
creep.pull(target: Creep): ScreepsReturnCode
creep.transfer(target: GameObject, resource: ResourceType, amount: Int?): ScreepsReturnCode
creep.withdraw(target: Structure, resource: ResourceType, amount: Int?): ScreepsReturnCode

// GameObject methods (inherited by Creep)
gameObject.findPathTo(pos: Position, options: FindPathOptions?): Array<Position>
gameObject.findClosestByPath(positions: Array<T>, options: FindPathOptions?): T?
gameObject.findClosestByRange(positions: Array<T>): T?
gameObject.findInRange(positions: Array<T>, range: Int): Array<T>
gameObject.getRangeTo(pos: Position): Int

// Utility functions
getObjectsByPrototype(prototype: JsClass<T>): Array<T>
findPath(fromPos: Position, toPos: Position, options: FindPathOptions?): Array<Position>
findClosestByPath(fromPos: Position, positions: Array<T>, options: FindPathOptions?): T
findClosestByRange(fromPos: Position, positions: Array<T>): T
findInRange(fromPos: Position, positions: Array<T>, range: Int): Array<T>
getRange(a: Position, b: Position): Int
getTerrainAt(pos: Position): Terrain  // 0=plain, 1=wall, 2=swamp
getDirection(dx: Int, dy: Int): Direction
getTicks(): Int

// CostMatrix
val cm = CostMatrix()
cm.set(x, y, cost)
cm.get(x, y): Int
cm.clone(): CostMatrix

// Position creation
val pos: Position = jso { x = 10; y = 20 }
inline fun <T : Any> jso(block: T.() -> Unit): T = (js("{}") as T).apply(block)
```

## KNOWN_BUGS_FIXED
```
1. Non-deterministic role assignment: sortBy { it.id } before assigning roles
2. Duplicate role assignments: remove assigned creeps from ALL lists
3. PUSH only targeted neutralFlags: added fallback to enemyFlags
4. getActiveThreats() excluded healers: added ifEmpty { enemyCreeps } fallback
5. Target range 15 too restrictive: increased to 25
6. ENGAGE no-target stall: added fallback to push to flags
7. PUSH ignored nearby enemies: added check for enemies within 50 tiles of spawn
8. Kiting loop: added kiting detection and anti-kiting behavior
9. Flanking into walls: added terrain check and pathfinding
10. Tower selection: changed WorldState.towers to WorldState.getMyTowers()
```

## IMPROVEMENT_IDEAS
```
- Micro: kite with ranged units, focus fire, body blocking
- Macro: dynamic squad splitting based on threat distribution
- Economy: optimize carrier pathing, multi-container support
- Tactics: feints, bait, retreat and regroup
- Analysis: predict enemy movement, track cooldowns
```
