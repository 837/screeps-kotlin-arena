package season2.ctf

import screeps.api.*

fun Position.directionTo(other: Position): Direction {
    return getDirection(other.x - x, other.y - y)
}

class Formation {

    sealed interface State
    data object FormingUp : State
    data object Moving : State
    data class Attack(val target: GameObject) : State {
        override fun toString(): String {
            return "Attack(target=${target.id})"
        }
    }

    var lastState: State? = null

    fun updateState(state: State, ordered: Array<Creep>) {
        if (lastState != state) {
            println("formation ${ordered.map { it.id }} state changed to $state")
            lastState = state
        }
    }

    fun moveTo(
        target: Position,
        ordered: Array<Creep>,
        enemyCreeps: Array<Creep>,
        findPathOptions: FindPathOptions? = null,
    ) {
        ordered.ifEmpty { return@moveTo  }
        val leader = ordered.first()
        val state = if (!chainLinked(ordered)) {
            FormingUp
        } else {
            Moving
        }
        updateState(state, ordered)

        when (state) {
            FormingUp -> formUpWithFetch(ordered, enemyCreeps)
            Moving -> {
                pullChain(ordered)
                if (findPathOptions != null) {
                    leader.moveTo(target, findPathOptions)
                } else {
                    leader.moveTo(target)
                }
            }

            is Attack -> {} // do nothing
        }
    }

    private fun isFast(c: Creep): Boolean {
        // "a lot of move parts" heuristic: >= 50% MOVE or at least 10 MOVE
        val m = c.body.count { it.type == MOVE }
        return m * 2 >= c.body.size
    }

    private fun chainLinked(ordered: Array<Creep>): Boolean {
        for (i in 0 until ordered.lastIndex) {
            if (ordered[i].getRangeTo(ordered[i + 1]) > 1) return false
        }
        return true
    }

    /**
     * FORM-UP with assistance:
     * - If someone is not adjacent to their predecessor, try to assign a "tug" (fast creep)
     *   to go fetch and pull them intoition.
     * - Otherwise followers just move toward their predecessor.
     * - Leader DOES NOT advance here (keeps the group from breaking).
     */
    private fun formUpWithFetch(
        ordered: Array<Creep>,
        enemyCreeps: Array<Creep>,
    ) {
        val leader = ordered.first()

        val laggards = ordered
            .asSequence()
            .withIndex()
            .filter { it.value != leader }
            .filter { !isFast(it.value) }
            // not yet in position
            .filter { (i, c) -> c.getRangeTo(ordered[i - 1]) > 1 }
            .toMutableList()

        val tugs = ordered
            .filter { it != leader }
            .filter { isFast(it) }
            .sortedBy { it.getRangeTo(leader) } // stable-ish
            .toMutableList()

        val usedTugs = mutableSetOf<String>()
        val beingFetched = mutableSetOf<String>()


        // Greedy: for each laggard, pick nearest available tug that is NOT itself a laggard
        for ((idx, lag) in laggards) {
            val prev = ordered[idx - 1]

            // check if we only need to swap to restore order
            if (lag.getRangeTo(prev) == 1){
                prev.pull(lag)
                lag.pull(prev)
                prev.move(prev.directionTo(lag))
                continue
            }


            if (beingFetched.contains(lag.id)) continue

            val tug = tugs
                .asSequence()
                .filter { it.id !in usedTugs }
                .filter { it.id != lag.id }
                .minByOrNull { candidate -> candidate.getRangeTo(lag) }

            if (tug != null) {
                usedTugs.add(tug.id)
                beingFetched.add(lag.id)
                println("${tug.id} fetching ${lag.id}")


                // Step 1: tug goes to the laggard until adjacent
                if (tug.getRangeTo(lag) > 1) {
                    when (val res = tug.moveTo(lag, FindPathOptions(ignore = enemyCreeps))) {
                        OK, ERR_TIRED -> {} // do nothing
                        else -> println("${tug.id} unable to move 1. $res")
                    }

                } else if (tug.getRangeTo(prev) > 1) {
                    // Step 2: attach and drag laggard toward its correct predecessor
                    tug.pull(lag)
                    lag.move(lag.directionTo(tug)) // required for being pulled

                    // Drag destination: get the laggard adjacent to its predecessor
                    // Tug moves toward the predecessor; laggard gets dragged along
                    when (val res = tug.moveTo(prev, FindPathOptions(ignore = enemyCreeps))) {
                        OK, ERR_TIRED -> {} // do nothing
                        else -> println("${tug.id} unable to move 2. $res")
                    }
                } else {
                    // Step 3: swap position
                    println("putting laggard ${lag.id} into position")
                    tug.pull(lag)
                    lag.move(lag.directionTo(tug))
                    tug.move(tug.directionTo(lag))
                }
            }
        }

        // Everyone else that isn't being fetched just closes up normally.
        // IMPORTANT: don't fight the towing; if a laggard is being fetched, let it be dragged.
        for (i in 1..ordered.lastIndex) {
            val me = ordered[i]
            val prev = ordered[i - 1]

            if (me.id in beingFetched || me.id in usedTugs) {
                continue
            }

            if (me.getRangeTo(prev) > 1) {
                me.moveTo(prev, FindPathOptions(ignore = enemyCreeps))
            } else {
                // stay "ready" for pulling when the chain starts moving
                me.move(me.directionTo(prev))
            }
        }
    }

    private fun pullChain(ordered: Array<Creep>) {
        // pull links (must be adjacent)
        for (i in 0 until ordered.lastIndex) {
            ordered[i].pull(ordered[i + 1])
        }
        // pulled creeps must "move" toward their puller
        for (i in 1..ordered.lastIndex) {
            ordered[i].move(ordered[i].directionTo(ordered[i - 1]))
        }
    }

}