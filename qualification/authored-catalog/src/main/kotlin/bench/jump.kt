package bench

import support.*
fun traverse(log: Log, limit: Int) {
    outer@ for (a in 1..limit) {
        for (b in 1..2) {
            log.mark("$a.$b", Unit)
            if (b == 2) break@outer
        }
    }
}
