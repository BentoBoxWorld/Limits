package world.bentobox.limits.objects;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.Map;

import org.bukkit.Material;
import org.bukkit.World.Environment;
import org.junit.jupiter.api.Test;

/**
 * Entries that cannot be read from a saved island must be dropped without losing the rest of the data.
 */
class NamespacedKeyAdaptersTest {

    @Test
    void testMapAdapterSkipsInvalidNames() throws IOException {
        assertEquals(Map.of(Material.HOPPER.getKey(), 3),
                new NamespacedKeyMapAdapter().fromJson("{\"NOT A KEY!\": 5, \"HOPPER\": 3}"));
    }

    @Test
    void testMapAdapterSkipsInvalidKeyObjects() throws IOException {
        assertEquals(Map.of(Material.HOPPER.getKey(), 3), new NamespacedKeyMapAdapter().fromJson("""
                [[{"namespace": "minecraft", "key": "not a key!"}, 5],
                 [{"namespace": "minecraft", "key": "hopper"}, 3]]"""));
    }

    @Test
    void testEnvAdapterSkipsInvalidNamesAndEnvironments() throws IOException {
        assertEquals(Map.of(Environment.NETHER, Map.of(Material.HOPPER.getKey(), 3)),
                new EnvNamespacedKeyMapAdapter().fromJson("""
                        {"MOON": {"HOPPER": 9}, "NETHER": {"NOT A KEY!": 5, "HOPPER": 3}}"""));
    }
}
