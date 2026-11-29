package fixture

fun slow(n: Int) = lab.Trace.value("slow", n) >= 5
