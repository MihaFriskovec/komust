package fixture
import lab.Trace

fun integration(n:Int): Boolean = Trace.value("integration", n) >= 5
