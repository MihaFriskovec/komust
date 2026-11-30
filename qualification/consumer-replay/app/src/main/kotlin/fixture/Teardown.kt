package fixture
import lab.Trace

fun teardown(n:Int): Boolean = Trace.value("teardown", n) >= 5
