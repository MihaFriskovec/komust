package suite;
import fixture.CacheSiteKt;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertTrue;
public class CacheTest {
    @Test public void usesInputs() throws Exception {
        assertTrue(CacheSiteKt.cacheSite(Helper.input()), "helper boundary");
        try (var stream=getClass().getResourceAsStream("/input.txt")) {
            int n=Integer.parseInt(new String(stream.readAllBytes(), StandardCharsets.UTF_8).trim());
            assertTrue(CacheSiteKt.cacheSite(n), "resource boundary");
        }
    }
}
