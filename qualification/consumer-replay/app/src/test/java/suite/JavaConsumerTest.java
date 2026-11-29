package suite;
import fixture.JavaSiteKt;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertTrue;
public class JavaConsumerTest {
    @Test public void javaBoundary() {assertTrue(JavaSiteKt.javaSite(5),"Java equality");}
}
