package bench

import support.*
fun action(s: State): Action = when(s) {
    Pending -> Action.RETRY
    Done -> Action.KEEP
    Failed -> Action.STOP
}
