package season2.ctf

import screeps.api.Creep
import screeps.api.ERR_NOT_IN_RANGE
import screeps.api.FindPathOptions
import screeps.api.Flag
import screeps.api.RESOURCE_ENERGY
import screeps.api.get
import screeps.api.structures.*
import kotlin.compareTo

object TowerUtils {
    fun runTower(tower: WorldState.TowerInfo, enemies: List<WorldState.CreepInfo>, allies: List<WorldState.CreepInfo>) {
        // Check if tower can fire (has energy and not on cooldown)
        if (tower.energy <= 0 || tower.cooldown > 0) return

        // 1. Shoot Enemies (Priority) - target enemies with most heal/attack potential
        val bestEnemyTarget = enemies
            .filter { tower.tower.getRangeTo(it.creep) <= 20 }
            .maxByOrNull { enemy ->
                val dist = tower.tower.getRangeTo(enemy.creep)
                val effectiveDamage = maxOf(0, 1000 - maxOf(0, dist - 1) * 50)
                val healerBonus = if (enemy.canHeal) 100 else 0
                effectiveDamage + healerBonus + enemy.threatLevel
            }

        if (bestEnemyTarget != null) {
            tower.tower.attack(bestEnemyTarget.creep)
            return
        }

        // 2. Heal damaged allies
        val bestHealTarget = allies
            .filter {tower.tower.getRangeTo(it.creep) <= 20 }
            .maxByOrNull { ally ->
                val missingHits = ally.hitsMax - ally.hits
                val dist = tower.tower.getRangeTo(ally.creep)
                val effectiveHeal = maxOf(0, 600 - maxOf(0, dist - 1) * 30)
                // Prioritize: most damaged that we can meaningfully heal
                minOf(missingHits, effectiveHeal)
            }

        if (bestHealTarget != null) {
            tower.tower.heal(bestHealTarget.creep)
        }
    }
    fun withdrawFromContainerAndBringToTower(
        creep: Creep,
        tower: StructureTower,
        container: StructureContainer,
        flagAtTower: Flag,
        moveOpts: FindPathOptions? = null
    ) {
        if (creep.store[RESOURCE_ENERGY] == 0) {
            if (creep.withdraw(container, RESOURCE_ENERGY) == ERR_NOT_IN_RANGE) {
                creep.moveTo(container, moveOpts)
            }
        } else {
            if (tower.my == true) {
                if (creep.transfer(tower, RESOURCE_ENERGY) == ERR_NOT_IN_RANGE) {
                    creep.moveTo(tower, moveOpts)
                }
            } else {
                if (creep.getRangeTo(flagAtTower) > 0) {
                    creep.moveTo(flagAtTower, moveOpts)
                }
            }
        }
    }
}