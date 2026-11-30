package suite
import org.junit.jupiter.api.*
class RedSetupTest {
    companion object { @JvmStatic @BeforeAll fun broken(){ error("fixture setup failed") } }
    @Test fun neverStarted() { error("unexpected execution") }
}
