package bench

import support.*
fun decide(allowed: () -> Boolean, record: () -> Boolean) = allowed() && record()
