# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

This is a Kotlin project for [Screeps Arena](https://arena.screeps.com/) - a programming game where you write AI scripts that compete against other players' scripts. The Kotlin code compiles to JavaScript. Different seasons and game modes exist; **the current focus is Season 2 CTF (Capture The Flag)**.
Each game goes exactly 2000 ticks. The game loop is called `loop()` and runs every tick.
The game is played on a 100x100 grid and has different ground tiles and obstacles.

## Build Commands

```bash
# Initial setup (required once, or when adding new arenas)
./gradlew setup-screeps-arenas

# Build after code changes
./gradlew assemble
```

## Testing
Ask the user to test the code in the Arena.

## Architecture

### Module Structure

- **types/** - Kotlin external interfaces wrapping Screeps Arena API
  - `src/jsMain/kotlin/screeps/api/` - Kotlin types to use in game code
  - `typings/*.d.ts` - Original TypeScript definitions for reference (constants, API signatures)
- **starter/** - Game AI implementations that depend on types module
- **arenas/** - Separate Node.js packages for each arena, importing compiled starter via symlinks

### Season 2 CTF Rules

- **Objective**: Capture all enemy flags by stepping on them. Win by leaving opponent with 0 flags at the same moment.
- **Time limit**: 2000 ticks. If time expires, player controlling more flags wins. Tie = draw.
- **Starting units**: 14 creeps, 1 home flag, 1 empty tower at base
- **Map**: 2 neutral flags in middle, each linked to a tower
- **Towers**: Must be charged with energy to attack/heal. Energy available in containers near each tower.
- **Body parts**: Spawn in the river (middle of map). Stepping on them adds the part to creep's body (with 0 hits).

### CTF Creep Composition (14 total)

| Role | Count | Body Parts | Purpose |
|------|-------|------------|---------|
| Attackers | 4 | ATTACK, MOVE, TOUGH | Melee damage dealers |
| Ranged | 4 | RANGED_ATTACK, MOVE | Ranged damage dealers |
| Healers | 4 | HEAL, MOVE | Keep allies alive |
| Carriers | 2 | CARRY, MOVE | Supply towers with energy |

Use `creep.body` to inspect body parts: `creep.body.any { it.type == ATTACK }`

### Current Season 2 CTF Files

- **CaptureTheFlag.kt** - Main game loop: role assignment, phase-based combat AI, squad management
- **WorldState.kt** - World state tracking, enemy behavior detection, strategy analysis
- **TowerUtils.kt** - Tower targeting logic with damage/heal calculations based on distance falloff
- **MoveUtils.kt** - Movement utilities
- **Formation.kt** - Chain-based movement system using `pull()` mechanic (currently unused)

### Game Loop Entry Point

```kotlin
@OptIn(ExperimentalJsExport::class)
@JsExport
fun loop() {
    runWithSourceMapSupport {
        // Game logic here
    }
}
```

## Current AI Implementation

### WorldState.kt - State Tracking

Singleton object that tracks all game entities and analyzes enemy behavior each tick.

**Key Data Classes:**
- `CreepInfo` - Enhanced creep data with body part health tracking, combat abilities, behavior
- `FlagInfo` - Flag with owner info and spawn flag identification
- `TowerInfo` - Tower with energy and cooldown tracking
- `BodyPartStatus` - Tracks functional vs damaged body parts

**Enemy Behavior Detection (`CreepBehavior` enum):**
- `RUSHING_DIRECT` / `RUSHING_FLANK` - Moving toward our spawn
- `MOVING_TO_NEUTRAL_1` / `MOVING_TO_NEUTRAL_2` - Going for neutral flags
- `ATTACKING` - In combat range
- `KITING` - Moving away while staying in attack range (hit and run)
- `DEFENDING` - Staying near their spawn
- `RETREATING` - Moving away/damaged
- `HEALING` / `IDLE` / `UNKNOWN`

**Enemy Strategy Detection (`EnemyStrategy` enum):**
- `RUSHING` - All enemies moving toward our flag
- `SPLIT_ATTACK` - Two groups attacking from different sides
- `FLANKING` - Going around the edges
- `DEFENDING` - Staying near their flag
- `RETREATING` - Moving away
- `PICKING_OFF` - Targeting isolated creeps

**Kiting Detection:**
- Tracks consecutive kiting ticks per enemy (`kitingTickCount`)
- `KITING_THRESHOLD = 3` ticks to consider sustained kiting
- `isEnemyKitingHard` flag when 2+ enemies kiting or total ticks exceed threshold

**Key Utility Functions:**
- `getMyActiveCombat()` / `getActiveThreats()` - Creeps that can deal damage
- `getMyActiveHealers()` / `getMyActiveAttackers()` / `getMyActiveRanged()`
- `getMyDamagedCreeps()` - Creeps needing healing
- `getEnemiesNearSpawn(range)` - Enemies within range of our spawn
- `getEnemiesKiting()` / `getEnemiesFlanking()` / `getEnemiesGoingNeutral()`
- `getTotalMyThreat()` / `getTotalEnemyThreat()` - Combat strength comparison

### CaptureTheFlag.kt - Combat AI

**Phase System (`Phase` enum):**
- `DEFEND` - Stay at spawn, spread out defense, don't chase too far
- `ENGAGE` - Fight enemies in our zone, free-for-all targeting
- `PUSH` - Capture flags, help allies fight enemies near spawn first
- `INTERCEPT` - Send squad to intercept flankers/neutral cappers

**Phase Stabilization:**
- `MIN_PHASE_DURATION = 30` ticks before switching phases
- Prevents jittering between phases
- Critical situations (sneakers) override stabilization

**Squad Configuration (`SquadConfig` enum):**
- `ALL_SQUAD1` - Everyone together (early game, rushing enemy)
- `BALANCED_SPLIT` - 50/50 split for two-direction threats
- `MAIN_PLUS_INTERCEPT` - 2/3 main defense, 1/3 intercept team

**Role Assignment (sorted by ID for consistency):**
1. Flag Guard - First healer stays on spawn flag
2. Spawn Carrier - Feeds tower energy
3. Second Carrier - Guards captured neutral flags
4. Combat creeps - Assigned to squads

**Anti-Kiting Logic:**
- Early game + strong kiting → Return to spawn (within 5 tiles)
- Late game + kiting → Encircle strategy (1/3 flank, 2/3 chase)
- Flanking uses pathfinding (`findPathTo`) to avoid obstacles

### TowerUtils.kt - Tower AI

**Tower Targeting Priority:**
1. Attack enemies within range 20 (prioritize healers, high threat)
2. Heal damaged allies

**Damage/Heal Calculation:**
- Base: 1000 damage, 600 heal at range 1
- Falloff: -50 damage / -30 heal per tile from optimal range

## Key Game Constants

### Combat
- `ATTACK_POWER = 30` (melee, range 1) per ATTACK part
- `RANGED_ATTACK_POWER = 10` (range 1-3) per RANGED_ATTACK part
- `HEAL_POWER = 12` (adjacent), `RANGED_HEAL_POWER = 4` (range 1-3) per HEAL part

### Tower (range 20, cooldown 10 ticks)
- `TOWER_POWER_ATTACK = 1000`, `TOWER_POWER_HEAL = 600`
- Falloff: -50 damage / -30 heal per tile

### Body Parts
- `BODYPART_HITS = 100` per part, `MAX_CREEP_SIZE = 50` parts

## Pathfinding API (from types module)

```kotlin
// Find path avoiding obstacles
val path = creep.findPathTo(targetPos, options)

// Check terrain
val terrain = getTerrainAt(pos)  // TERRAIN_PLAIN, TERRAIN_WALL, TERRAIN_SWAMP

// Get direction from coordinates
val dir = getDirection(dx, dy)

// Create position object
val pos: Position = jso { x = 10; y = 20 }

// FindPathOptions
jso<FindPathOptions> {
    ignore = arrayOf(creep1, creep2)  // Objects to ignore as obstacles
    costMatrix = CostMatrix()  // Custom costs
    plainCost = 2
    swampCost = 10
}
```

### Creep Actions
- `attack(target)` - melee attack (range 1)
- `rangedAttack(target)` - ranged attack (range 1-3)
- `rangedMassAttack()` - AoE damage within range 3
- `heal(target)` / `rangedHeal(target)` - healing
- `move(direction)` / `moveTo(target, options?)` - movement
- `pull(target)` - drag another creep

### Utility Functions (from game/utils)
- `getObjectsByPrototype(Class)` - get all objects of a type
- `findClosestByRange(pos, targets)` / `findClosestByPath(pos, targets, opts?)`
- `findInRange(pos, targets, range)` - find objects within range
- `getRange(a, b)` - linear distance between positions
- `getTicks()` - current game tick

## Common Patterns

### Creating JS Objects in Kotlin
```kotlin
inline fun <T : Any> jso(block: T.() -> Unit): T = (js("{}") as T).apply(block)

// Usage
val opts: FindPathOptions = jso { plainCost = 1; swampCost = 5 }
```

### Sorting for Consistent Ordering
Always sort by ID when assigning roles to prevent jittering:
```kotlin
val allHealers = WorldState.getMyActiveHealers().sortedBy { it.id }.map { it.creep }
```

### Safe List Operations
```kotlin
val first = list.removeFirstOrNull()  // Returns null if empty
val item = list.getOrElse(index) { defaultValue }
```
