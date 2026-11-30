package fixture
import lab.Trace

fun javaSite(n:Int): Boolean = Trace.value("javaSite", n) >= 5
