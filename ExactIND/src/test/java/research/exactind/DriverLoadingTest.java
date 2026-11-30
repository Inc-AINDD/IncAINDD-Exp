package research.exactind;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.assertTrue;

public class DriverLoadingTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void algorithmChildLoaderWithoutJdbcServiceDiscovery() throws Exception {
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        ClassLoader platform = ClassLoader.getPlatformClassLoader();
        // Simulate a host that initializes JDBC before loading the algorithm plugin.
        Thread.currentThread().setContextClassLoader(platform);
        try {
            DriverManager.getDrivers();
            URL[] urls = {
                Engine.class.getProtectionDomain().getCodeSource().getLocation(),
                org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation()
            };
            try (URLClassLoader plugin = new URLClassLoader(urls, platform)) {
                Class<?> engineType = plugin.loadClass("research.exactind.Engine");
                Path state = temp.getRoot().toPath().resolve("plugin-state");
                try (AutoCloseable engine = (AutoCloseable)engineType
                        .getConstructor(Path.class, List.class, boolean.class)
                        .newInstance(state, Arrays.asList("A", "B"), true)) {
                    engineType.getMethod("updateTuple", List.class, boolean.class)
                        .invoke(engine, Arrays.asList("x", "x"), true);
                    engineType.getMethod("checkpoint").invoke(engine);
                }
                assertTrue(state.resolve("generator.mv.db").toFile().isFile());
            }
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }
}
