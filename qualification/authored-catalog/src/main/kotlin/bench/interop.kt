package bench

import support.*
fun PlatformValue.size(): Int = javaValue()?.length ?: -1
