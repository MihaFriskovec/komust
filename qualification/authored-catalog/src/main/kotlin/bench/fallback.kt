package bench

import support.*
fun lookup(readId: () -> String?, defaultId: () -> String) = readId() ?: defaultId()
