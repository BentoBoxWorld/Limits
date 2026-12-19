package world.bentobox.limits.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.World.Environment;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.damage.DamageSource;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Painting;
import org.bukkit.entity.Villager;
import org.bukkit.event.vehicle.VehicleCreateEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import world.bentobox.bentobox.BentoBox;
import world.bentobox.bentobox.api.user.Notifier;
import world.bentobox.bentobox.api.user.User;
import world.bentobox.bentobox.database.objects.Island;
import world.bentobox.bentobox.managers.IslandWorldManager;
import world.bentobox.bentobox.managers.IslandsManager;
import world.bentobox.bentobox.managers.LocalesManager;
import world.bentobox.bentobox.managers.PlaceholdersManager;
import world.bentobox.limits.EntityGroup;
import world.bentobox.limits.Limits;
import world.bentobox.limits.Settings;
import world.bentobox.limits.listeners.EntityLimitListener.AtLimitResult;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.persistence.PersistentDataContainerMock;
import world.bentobox.limits.objects.IslandBlockCount;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EntityLimitListenerTest {
    @Mock
    private Limits addon;
    private EntityLimitListener ell;
    @Mock
    private Island island;
    @Mock
    private LivingEntity ent;
    @Mock
    private BlockLimitsListener bll;
    @Mock
    private World world;
    @Mock
    private IslandsManager islandsManager;
    private List<Entity> collection;
    @Mock
    private Location location;
    private IslandBlockCount ibc;


    @BeforeEach
    void setUp() throws Exception {
        MockBukkit.mock();

        // Entity
        when(ent.getType()).thenReturn(EntityType.ENDERMAN);
        when(ent.getLocation()).thenReturn(location);
        when(ent.isInWorld()).thenReturn(true);
        withPdc(ent);
        // Island
        when(island.getUniqueId()).thenReturn(UUID.randomUUID().toString());
        when(island.inIslandSpace(any(Location.class))).thenReturn(true);

        ibc = new IslandBlockCount("test-island-id","BSkyBlock");
        // Seed initial entity count for ENDERMAN to 4 (to match the 4 in collection)
        ibc.incrementEntity(Environment.NORMAL, EntityType.ENDERMAN);
        ibc.incrementEntity(Environment.NORMAL, EntityType.ENDERMAN);
        ibc.incrementEntity(Environment.NORMAL, EntityType.ENDERMAN);
        ibc.incrementEntity(Environment.NORMAL, EntityType.ENDERMAN);
        when(bll.getIsland(anyString())).thenReturn(ibc);
        when(addon.getBlockLimitListener()).thenReturn(bll);
        // Delegate the count-mutation wrappers to the real IslandBlockCount so tests
        // can assert on counts. Mirrors BlockLimitsListener's contract: increment
        // creates the record, decrement is a no-op when there is none.
        doAnswer(inv -> {
            ibc.incrementEntity(inv.getArgument(1), inv.getArgument(2));
            return null;
        }).when(bll).incrementEntity(any(Island.class), any(Environment.class), any(EntityType.class));
        doAnswer(inv -> {
            IslandBlockCount target = bll.getIsland((String) inv.getArgument(0));
            if (target != null) {
                target.decrementEntity(inv.getArgument(1), inv.getArgument(2));
            }
            return null;
        }).when(bll).decrementEntity(anyString(), any(Environment.class), any(EntityType.class));

        FileConfiguration config = new YamlConfiguration();
        config.load("src/main/resources/config.yml");
        // Separate limits per dimension unless a test opts in to shared limits
        config.set(SHARED_DIMENSION_LIMITS, false);
        // Settings
        when(addon.getConfig()).thenReturn(config);
        Settings settings = new Settings(addon);
        when(addon.getSettings()).thenReturn(settings);

        // World
        when(location.getWorld()).thenReturn(world);
        when(ent.getWorld()).thenReturn(world);
        when(world.getEnvironment()).thenReturn(Environment.NORMAL);
        collection = new ArrayList<>();
        collection.add(ent);
        collection.add(ent);
        collection.add(ent);
        collection.add(ent);
        when(world.getNearbyEntities(any())).thenReturn(collection);

        // Enable game mode world and islands manager for event handler tests
        when(addon.inGameModeWorld(world)).thenReturn(true);
        when(addon.getIslands()).thenReturn(islandsManager);
        when(islandsManager.getIslandAt(any(Location.class))).thenReturn(Optional.of(island));
        when(islandsManager.getProtectedIslandAt(any(Location.class))).thenReturn(Optional.of(island));
        when(island.getUniqueId()).thenReturn("test-island-id");
        when(island.isSpawn()).thenReturn(false);
        when(addon.getGameModeName(world)).thenReturn("BSkyBlock");

        // Plugin/IWM for permission checks in hanging/breed events
        BentoBox bentoBox = mock(BentoBox.class);
        when(addon.getPlugin()).thenReturn(bentoBox);
        IslandWorldManager iwm = mock(IslandWorldManager.class);
        when(bentoBox.getIWM()).thenReturn(iwm);
        when(iwm.getPermissionPrefix(any(World.class))).thenReturn("bskyblock.");

        // User setup for notification in hanging place events
        User.setPlugin(bentoBox);
        LocalesManager localesManager = mock(LocalesManager.class);
        when(localesManager.get(any(), anyString())).thenReturn("limit hit");
        when(bentoBox.getLocalesManager()).thenReturn(localesManager);
        PlaceholdersManager placeholdersManager = mock(PlaceholdersManager.class);
        when(placeholdersManager.replacePlaceholders(any(Player.class), anyString())).thenAnswer(inv -> inv.getArgument(1));
        when(bentoBox.getPlaceholdersManager()).thenReturn(placeholdersManager);
        Notifier notifier = mock(Notifier.class);
        when(bentoBox.getNotifier()).thenReturn(notifier);

        ell = new EntityLimitListener(addon);
    }

    @AfterEach
    void tearDown() {
        User.clearUsers();
        MockBukkit.unmock();
    }

    /**
     * Test for {@link EntityLimitListener#atLimit(Island, Entity)}
     */
    @Test
    void testAtLimitUnderLimit() {
        AtLimitResult result = ell.atLimit(island, ent);
        assertFalse(result.hit());
    }

    /**
     * Test for {@link EntityLimitListener#atLimit(Island, Entity)}
     */
    @Test
    void testAtLimitAtLimit() {
        // The default limit for ENDERMAN is 5 (from config), and we have 4 already
        // Adding one more puts us at the limit
        ibc.incrementEntity(Environment.NORMAL, EntityType.ENDERMAN);
        AtLimitResult result = ell.atLimit(island, ent);
        assertTrue(result.hit());
        assertEquals(EntityType.ENDERMAN, result.getTypelimit().getKey());
        assertEquals(Integer.valueOf(5), result.getTypelimit().getValue());

    }

    /**
     * Test for {@link EntityLimitListener#atLimit(Island, Entity)}
     */
    @Test
    void testAtLimitUnderLimitIslandLimit() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ENDERMAN, 6);
        AtLimitResult result = ell.atLimit(island, ent);
        assertFalse(result.hit());
    }

    /**
     * Test for {@link EntityLimitListener#atLimit(Island, Entity)}
     */
    @Test
    void testAtLimitAtLimitIslandLimitNotAtLimit() {
        // Island limit of 6, we have 4 already, so 5th entity should not be at limit
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ENDERMAN, 6);
        ibc.incrementEntity(Environment.NORMAL, EntityType.ENDERMAN);
        AtLimitResult result = ell.atLimit(island, ent);
        assertFalse(result.hit());
    }

    /**
     * Test for {@link EntityLimitListener#atLimit(Island, Entity)}
     */
    @Test
    void testAtLimitAtLimitIslandLimit() {
        // Island limit of 6, we have 4, add 2 more to reach exactly 6
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ENDERMAN, 6);
        ibc.incrementEntity(Environment.NORMAL, EntityType.ENDERMAN);
        ibc.incrementEntity(Environment.NORMAL, EntityType.ENDERMAN);
        AtLimitResult result = ell.atLimit(island, ent);
        assertTrue(result.hit());
        assertEquals(EntityType.ENDERMAN, result.getTypelimit().getKey());
        assertEquals(Integer.valueOf(6), result.getTypelimit().getValue());

    }

    // --- Shared dimension limits (#310) ---

    private static final String SHARED_DIMENSION_LIMITS = "shared-dimension-limits";

    /** Rebuild the settings from the bundled config with shared dimension limits on, plus overrides. */
    private void useSharedDimensionLimits(Map<String, Object> overrides) throws Exception {
        FileConfiguration config = new YamlConfiguration();
        config.load("src/main/resources/config.yml");
        config.set(SHARED_DIMENSION_LIMITS, true);
        overrides.forEach(config::set);
        when(addon.getConfig()).thenReturn(config);
        Settings settings = new Settings(addon);
        when(addon.getSettings()).thenReturn(settings);
    }

    @Test
    void testSeparateDimensionLimitsCountEachDimensionAlone() {
        // 4 endermen in the overworld (from setUp) and 1 in the nether; the limit is 5 in each
        ibc.incrementEntity(Environment.NETHER, EntityType.ENDERMAN);

        assertFalse(ell.atLimit(island, EntityType.ENDERMAN, Environment.NORMAL).hit());
        assertFalse(ell.atLimit(island, EntityType.ENDERMAN, Environment.NETHER).hit());
    }

    @Test
    void testSharedLimitCountsEveryDimension() throws Exception {
        useSharedDimensionLimits(Map.of());
        ibc.incrementEntity(Environment.NETHER, EntityType.ENDERMAN);

        for (Environment env : List.of(Environment.NORMAL, Environment.NETHER, Environment.THE_END)) {
            AtLimitResult result = ell.atLimit(island, EntityType.ENDERMAN, env);
            assertTrue(result.hit(), env.name());
            assertEquals(Integer.valueOf(5), result.getTypelimit().getValue());
        }
    }

    @Test
    void testSharedLimitIgnoresNetherOverride() throws Exception {
        useSharedDimensionLimits(Map.of("entitylimits-nether.ENDERMAN", 100));
        ibc.incrementEntity(Environment.NETHER, EntityType.ENDERMAN);

        AtLimitResult result = ell.atLimit(island, EntityType.ENDERMAN, Environment.NETHER);
        assertTrue(result.hit(), "the overworld limit of 5 applies, not the nether's 100");
        assertEquals(Integer.valueOf(5), result.getTypelimit().getValue());
        verify(addon).logWarning(org.mockito.ArgumentMatchers.contains("entitylimits-nether"));
    }

    @Test
    void testSharedLimitUsesOverworldIslandLimitAndOffset() throws Exception {
        useSharedDimensionLimits(Map.of());
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ENDERMAN, 6);
        ibc.setEntityLimit(Environment.NETHER, EntityType.ENDERMAN, 1);
        ibc.setEntityLimitsOffset(Environment.NORMAL, EntityType.ENDERMAN, 1);
        ibc.incrementEntity(Environment.NETHER, EntityType.ENDERMAN);
        ibc.incrementEntity(Environment.THE_END, EntityType.ENDERMAN);

        assertFalse(ell.atLimit(island, EntityType.ENDERMAN, Environment.NETHER).hit(), "6 of 6 + 1");
        ibc.incrementEntity(Environment.NETHER, EntityType.ENDERMAN);
        AtLimitResult result = ell.atLimit(island, EntityType.ENDERMAN, Environment.NETHER);
        assertTrue(result.hit());
        assertEquals(Integer.valueOf(7), result.getTypelimit().getValue());
    }

    @Test
    void testSharedGroupLimitSumsEveryDimension() throws Exception {
        useSharedDimensionLimits(Map.of("entitygrouplimits.Monsters.limit", 3));
        ibc.incrementEntity(Environment.NORMAL, EntityType.SKELETON);
        ibc.incrementEntity(Environment.NORMAL, EntityType.SKELETON);
        ibc.incrementEntity(Environment.THE_END, EntityType.STRAY);

        AtLimitResult result = ell.atLimit(island, EntityType.SKELETON, Environment.NETHER);
        assertTrue(result.hit());
        assertEquals("Monsters", result.getGrouplimit().getKey().getName());
    }

    // --- CreatureSpawnEvent tests ---

    @Test
    void testCreatureSpawnShoulderEntityIgnored() {
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);
        CreatureSpawnEvent event = new CreatureSpawnEvent(chicken, SpawnReason.SHOULDER_ENTITY);

        ell.onCreatureSpawn(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void testCreatureSpawnBreedingNonVillagerIgnored() {
        LivingEntity cow = mockEntity(EntityType.COW, location);
        CreatureSpawnEvent event = new CreatureSpawnEvent(cow, SpawnReason.BREEDING);

        ell.onCreatureSpawn(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void testCreatureSpawnOutsideGameModeWorldIgnored() {
        when(addon.inGameModeWorld(world)).thenReturn(false);

        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);
        CreatureSpawnEvent event = new CreatureSpawnEvent(chicken, SpawnReason.NATURAL);

        ell.onCreatureSpawn(event);

        assertFalse(event.isCancelled());
        verify(islandsManager, never()).getIslandAt(any(Location.class));
    }

    @Test
    void testCreatureSpawnOnSpawnIslandAllowed() {
        when(island.isSpawn()).thenReturn(true);

        // Put CHICKEN at its limit (10 in config) by adding 10 chickens
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);
        List<Entity> chickens = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            chickens.add(mockEntity(EntityType.CHICKEN, location));
        }
        when(world.getNearbyEntities(any())).thenReturn(chickens);

        CreatureSpawnEvent event = new CreatureSpawnEvent(chicken, SpawnReason.NATURAL);

        ell.onCreatureSpawn(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void testSpawnerSpawnReasonNoPlayerNotification() {
        // Put CHICKEN at limit (10 from config) so it gets cancelled
        // Pre-fill with 10 chickens
        for (int i = 0; i < 10; i++) {
            ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);
        }
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);

        CreatureSpawnEvent event = new CreatureSpawnEvent(chicken, SpawnReason.SPAWNER);

        ell.onCreatureSpawn(event);

        assertTrue(event.isCancelled());
        // tellPlayers returns early for SPAWNER reason, so no player messages
        // (no exception from missing User/notification mocks confirms this)
    }

    // --- HangingPlaceEvent tests ---

    @Test
    void testHangingPlaceNullPlayerIgnored() {
        Hanging hanging = withPdc(mock(Hanging.class));
        when(hanging.getLocation()).thenReturn(location);
        when(hanging.getWorld()).thenReturn(world);
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        HangingPlaceEvent event = new HangingPlaceEvent(hanging, null, block, BlockFace.SOUTH, EquipmentSlot.HAND, null);

        ell.onBlock(event);

        assertFalse(event.isCancelled());
    }

    // --- EntityBreedEvent tests ---

    @Test
    void testBreedingOpPlayerBypasses() {
        // Create an op player as breeder
        Player opPlayer = mock(Player.class);
        when(opPlayer.isOp()).thenReturn(true);

        // Create child, father, mother as Chicken mocks (implements Breedable)
        Chicken child = mockChicken();
        Chicken father = mockChicken();
        Chicken mother = mockChicken();

        // Set CHICKEN limit to 0 so any entity would be over limit
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CHICKEN, 0);

        EntityBreedEvent event = new EntityBreedEvent(child, mother, father, opPlayer, null, 0);

        ell.onBreed(event);

        // Op player bypasses — setBreed(false) should NOT be called
        verify(father, never()).setBreed(false);
        verify(mother, never()).setBreed(false);
    }

    @Test
    void testBreedingNaturalAtLimitCancelsCoolsDownParentsAndDoesNotNotify() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CHICKEN, 0);
        Chicken child = mockChicken();
        Chicken father = mockChicken();
        Chicken mother = mockChicken();

        // Null breeder = natural breeding (e.g. bees, foxes, villagers)
        EntityBreedEvent event = new EntityBreedEvent(child, mother, father, null, null, 0);

        ell.onBreed(event);

        assertTrue(event.isCancelled());
        verify(father).setBreed(false);
        verify(mother).setBreed(false);
        // No player caused this — the hit-limit notification must be suppressed
        MockBukkit.getMock().getScheduler().performOneTick();
        verify(world, never()).getNearbyEntities(any(Location.class), anyDouble(), anyDouble(), anyDouble());
    }

    @Test
    void testBreedingNaturalUnderLimitNotCancelled() {
        // CHICKEN limit is 10 from config; count is zero
        Chicken child = mockChicken();
        Chicken father = mockChicken();
        Chicken mother = mockChicken();

        EntityBreedEvent event = new EntityBreedEvent(child, mother, father, null, null, 0);

        ell.onBreed(event);

        assertFalse(event.isCancelled());
        verify(father, never()).setBreed(false);
        verify(mother, never()).setBreed(false);
    }

    @Test
    void testBreedingNonOpPlayerAtLimitCancelsAndNotifies() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CHICKEN, 0);
        Player breeder = mock(Player.class);
        when(breeder.isOp()).thenReturn(false);
        when(breeder.hasPermission(anyString())).thenReturn(false);
        Chicken child = mockChicken();
        Chicken father = mockChicken();
        Chicken mother = mockChicken();

        EntityBreedEvent event = new EntityBreedEvent(child, mother, father, breeder, null, 0);

        ell.onBreed(event);

        assertTrue(event.isCancelled());
        verify(father).setBreed(false);
        verify(mother).setBreed(false);
        // A player fed the animals — the hit-limit notification is sent to nearby players
        MockBukkit.getMock().getScheduler().performOneTick();
        verify(world).getNearbyEntities(any(Location.class), anyDouble(), anyDouble(), anyDouble());
    }

    @Test
    void testBreedingVillagersAtLimitCancelsAndCoolsDownParents() {
        // Villagers must hit the Breedable branch: AbstractVillager extends Breedable,
        // so a cancelled villager breed also puts the parents on cooldown.
        ibc.setEntityLimit(Environment.NORMAL, EntityType.VILLAGER, 0);
        Villager child = mockVillager();
        Villager father = mockVillager();
        Villager mother = mockVillager();

        EntityBreedEvent event = new EntityBreedEvent(child, mother, father, null, null, 0);

        ell.onBreed(event);

        assertTrue(event.isCancelled());
        verify(father).setBreed(false);
        verify(mother).setBreed(false);
    }

    // --- CreatureSpawn at-limit tests ---

    @Test
    void testCreatureSpawnAtLimitCancels() {
        // Set island-specific CHICKEN limit to 1, pre-fill with 1
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CHICKEN, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);

        CreatureSpawnEvent event = new CreatureSpawnEvent(chicken, SpawnReason.NATURAL);

        ell.onCreatureSpawn(event);

        assertTrue(event.isCancelled());
    }

    /**
     * UpgradeableSpawners replaces a mob killed from a stack by firing its own CreatureSpawnEvent
     * for the replacement and then adding it to the world, which fires a second one for the same
     * entity. Simulate both events through the LOW check and the MONITOR tracker.
     */
    private CreatureSpawnEvent fireSpawn(LivingEntity entity) {
        CreatureSpawnEvent event = new CreatureSpawnEvent(entity, SpawnReason.CUSTOM);
        ell.onCreatureSpawn(event);
        if (!event.isCancelled()) {
            ell.onCreatureSpawnTrack(event);
        }
        return event;
    }

    @Test
    void testSecondSpawnEventForSameEntityCountsOnce() {
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN);

        fireSpawn(chicken);
        fireSpawn(chicken);

        assertEquals(before + 1, ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN));
    }

    @Test
    void testSecondSpawnEventForSameEntityNotCancelledByItsOwnCount() {
        // One below the limit: the first event takes the last slot, and the second event for the
        // same entity must not count it against itself and cancel the real spawn.
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CHICKEN, 2);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);

        assertFalse(fireSpawn(chicken).isCancelled());
        assertFalse(fireSpawn(chicken).isCancelled());

        assertEquals(2, ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN));
    }

    @Test
    void testStackKillLeavesCountUnchanged() {
        // Kill one mob from a stack: the dead mob is decremented, its replacement counted once
        LivingEntity dead = mockEntity(EntityType.CHICKEN, location);
        fireSpawn(dead);
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN);

        ell.onEntityDeath(new EntityDeathEvent(dead, mock(DamageSource.class), new ArrayList<>()));
        LivingEntity replacement = mockEntity(EntityType.CHICKEN, location);
        fireSpawn(replacement);
        fireSpawn(replacement);

        assertEquals(before, ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN));
    }

    @Test
    void testCancelledFirstSpawnEventStillCheckedOnSecond() {
        // At the limit, the stacker's own event is cancelled (it ignores that and adds the mob
        // anyway). The real spawn event must be checked again and cancelled too.
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CHICKEN, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);

        assertTrue(fireSpawn(chicken).isCancelled());
        assertTrue(fireSpawn(chicken).isCancelled());

        assertEquals(1, ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN));
    }

    @Test
    void testCreatureSpawnBreedingVillagerProcessed() {
        // Set island-specific VILLAGER limit to 1, pre-fill with 1
        ibc.setEntityLimit(Environment.NORMAL, EntityType.VILLAGER, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.VILLAGER);
        Villager villager = withPdc(mock(Villager.class));
        when(villager.getType()).thenReturn(EntityType.VILLAGER);
        when(villager.getLocation()).thenReturn(location);
        when(villager.getWorld()).thenReturn(world);
        when(villager.getUniqueId()).thenReturn(UUID.randomUUID());

        CreatureSpawnEvent event = new CreatureSpawnEvent(villager, SpawnReason.BREEDING);

        ell.onCreatureSpawn(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void testCreatureSpawnDebounceSkipsSecond() throws Exception {
        // Access justSpawned list via reflection
        Field justSpawnedField = EntityLimitListener.class.getDeclaredField("justSpawned");
        justSpawnedField.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<UUID> justSpawned = (List<UUID>) justSpawnedField.get(ell);

        // Set CHICKEN at limit
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CHICKEN, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);

        // Add entity UUID to justSpawned (debounce)
        justSpawned.add(chicken.getUniqueId());

        CreatureSpawnEvent event = new CreatureSpawnEvent(chicken, SpawnReason.NATURAL);

        ell.onCreatureSpawn(event);

        assertFalse(event.isCancelled());
    }

    // --- Bee hive tests ---

    @Test
    void testBeehiveExitAtLimitNotCancelled() {
        // A bee leaving its hive was decremented when it entered (ENTER_BLOCK), so the exit
        // must never be limit-checked — cancelling it strands the bee in the hive and the
        // server retries forever, spamming the hit-limit message.
        ibc.setEntityLimit(Environment.NORMAL, EntityType.BEE, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.BEE);
        LivingEntity bee = mockEntity(EntityType.BEE, location);

        CreatureSpawnEvent event = new CreatureSpawnEvent(bee, SpawnReason.BEEHIVE);

        ell.onCreatureSpawn(event);

        assertFalse(event.isCancelled());
        verify(islandsManager, never()).getIslandAt(any(Location.class));
    }

    @Test
    void testBeehiveExitStillCounted() throws Exception {
        // Exempting the exit from the limit check must not exempt it from counting.
        LivingEntity bee = mockEntity(EntityType.BEE, location);
        CreatureSpawnEvent event = new CreatureSpawnEvent(bee, SpawnReason.BEEHIVE);

        ell.onCreatureSpawnTrack(event);

        assertEquals(1, ibc.getEntityCount(Environment.NORMAL, EntityType.BEE));
        assertEquals("test-island-id", entityIslandMap().get(bee.getUniqueId()));
    }

    @Test
    void testBeeHiveEnterExitCycleNetZero() throws Exception {
        // Full cycle: a counted bee enters a hive (ENTER_BLOCK removal decrements) and is
        // later released (BEEHIVE spawn re-increments) — the count must end where it started.
        LivingEntity bee = mockEntity(EntityType.BEE, location);
        ibc.incrementEntity(Environment.NORMAL, EntityType.BEE);
        entityIslandMap().put(bee.getUniqueId(), "test-island-id");

        ell.onEntityRemove(new EntityRemoveEvent(bee, EntityRemoveEvent.Cause.ENTER_BLOCK));
        assertEquals(0, ibc.getEntityCount(Environment.NORMAL, EntityType.BEE));

        LivingEntity released = mockEntity(EntityType.BEE, location);
        CreatureSpawnEvent exit = new CreatureSpawnEvent(released, SpawnReason.BEEHIVE);
        ell.onCreatureSpawn(exit);
        assertFalse(exit.isCancelled());
        ell.onCreatureSpawnTrack(exit);

        assertEquals(1, ibc.getEntityCount(Environment.NORMAL, EntityType.BEE));
    }

    // --- Copper golem / copper chest limit tests (#276) ---

    @Test
    void testCopperGolemAtChestLimitCancels() {
        // Building a copper golem turns its copper block into a copper chest with no place
        // event; the spawn must be cancelled when the COPPER_CHEST block limit is reached.
        when(bll.getCopperChestMaterial()).thenReturn(Material.COPPER_CHEST);
        when(bll.checkBlockLimit(any(Location.class), any())).thenReturn(1);
        LivingEntity golem = mockEntity(EntityType.COPPER_GOLEM, location);

        CreatureSpawnEvent event = new CreatureSpawnEvent(golem, SpawnReason.BUILD_COPPERGOLEM);

        ell.onCreatureSpawn(event);

        assertTrue(event.isCancelled());
        verify(bll).checkBlockLimit(location, Material.COPPER_CHEST.getKey());
    }

    @Test
    void testCopperGolemUnderChestLimitNotCancelled() {
        when(bll.getCopperChestMaterial()).thenReturn(Material.COPPER_CHEST);
        when(bll.checkBlockLimit(any(Location.class), any())).thenReturn(-1);
        LivingEntity golem = mockEntity(EntityType.COPPER_GOLEM, location);

        CreatureSpawnEvent event = new CreatureSpawnEvent(golem, SpawnReason.BUILD_COPPERGOLEM);

        ell.onCreatureSpawn(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void testCopperGolemTrackCountsChest() {
        // On a successful build the created copper chest must be counted so the limit is
        // enforceable and the count does not drift below reality.
        when(bll.getCopperChestMaterial()).thenReturn(Material.COPPER_CHEST);
        LivingEntity golem = mockEntity(EntityType.COPPER_GOLEM, location);

        CreatureSpawnEvent event = new CreatureSpawnEvent(golem, SpawnReason.BUILD_COPPERGOLEM);

        ell.onCreatureSpawnTrack(event);

        verify(bll).addBlockCount(location, Material.COPPER_CHEST.getKey());
    }

    // --- VehicleCreateEvent tests ---

    @Test
    void testVehicleCreateAtLimitCancels() {
        // Set island-specific MINECART limit to 1, pre-fill with 1
        ibc.setEntityLimit(Environment.NORMAL, EntityType.MINECART, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.MINECART);
        Minecart minecart = withPdc(mock(Minecart.class));
        when(minecart.getType()).thenReturn(EntityType.MINECART);
        when(minecart.getLocation()).thenReturn(location);
        when(minecart.getWorld()).thenReturn(world);
        when(minecart.getUniqueId()).thenReturn(UUID.randomUUID());

        VehicleCreateEvent event = new VehicleCreateEvent(minecart);

        ell.onMinecart(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void testVehicleCreateDebounceSkipsSecond() throws Exception {
        Field justSpawnedField = EntityLimitListener.class.getDeclaredField("justSpawned");
        justSpawnedField.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<UUID> justSpawned = (List<UUID>) justSpawnedField.get(ell);

        ibc.setEntityLimit(Environment.NORMAL, EntityType.MINECART, 1);
        Minecart minecart = withPdc(mock(Minecart.class));
        when(minecart.getType()).thenReturn(EntityType.MINECART);
        when(minecart.getLocation()).thenReturn(location);
        when(minecart.getWorld()).thenReturn(world);
        UUID minecartUuid = UUID.randomUUID();
        when(minecart.getUniqueId()).thenReturn(minecartUuid);

        List<Entity> minecarts = new ArrayList<>();
        minecarts.add(minecart);
        when(world.getNearbyEntities(any())).thenReturn(minecarts);

        // Add to justSpawned (debounce)
        justSpawned.add(minecartUuid);

        VehicleCreateEvent event = new VehicleCreateEvent(minecart);

        ell.onMinecart(event);

        assertFalse(event.isCancelled());
    }

    // --- HangingPlaceEvent at-limit and bypass tests ---

    @Test
    void testHangingPlaceAtLimitCancels() {
        // Set island-specific PAINTING limit to 1, pre-fill with 1
        ibc.setEntityLimit(Environment.NORMAL, EntityType.PAINTING, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.PAINTING);
        Painting painting = withPdc(mock(Painting.class));
        when(painting.getType()).thenReturn(EntityType.PAINTING);
        when(painting.getLocation()).thenReturn(location);
        when(painting.getWorld()).thenReturn(world);
        when(painting.getUniqueId()).thenReturn(UUID.randomUUID());

        Player player = mock(Player.class);
        when(player.isOp()).thenReturn(false);
        when(player.hasPermission(anyString())).thenReturn(false);

        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        HangingPlaceEvent event = new HangingPlaceEvent(painting, player, block, BlockFace.SOUTH, EquipmentSlot.HAND, null);

        ell.onBlock(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void testHangingPlaceOpPlayerBypasses() {
        // Set island-specific PAINTING limit to 1, pre-fill with 1
        ibc.setEntityLimit(Environment.NORMAL, EntityType.PAINTING, 1);
        Painting painting = withPdc(mock(Painting.class));
        when(painting.getType()).thenReturn(EntityType.PAINTING);
        when(painting.getLocation()).thenReturn(location);
        when(painting.getWorld()).thenReturn(world);
        when(painting.getUniqueId()).thenReturn(UUID.randomUUID());

        List<Entity> paintings = new ArrayList<>();
        paintings.add(painting);
        when(world.getNearbyEntities(any())).thenReturn(paintings);

        Player opPlayer = mock(Player.class);
        when(opPlayer.isOp()).thenReturn(true);

        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        HangingPlaceEvent event = new HangingPlaceEvent(painting, opPlayer, block, BlockFace.SOUTH, EquipmentSlot.HAND, null);

        ell.onBlock(event);

        assertFalse(event.isCancelled());
    }

    // --- Item frame limiting (#66) ---

    @Test
    void testItemFramePlaceAtLimitCancels() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ITEM_FRAME, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.ITEM_FRAME);
        ItemFrame frame = mockItemFrame();

        Player player = mock(Player.class);
        when(player.isOp()).thenReturn(false);
        when(player.hasPermission(anyString())).thenReturn(false);

        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        HangingPlaceEvent event = new HangingPlaceEvent(frame, player, block, BlockFace.SOUTH, EquipmentSlot.HAND, null);

        ell.onBlock(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void testItemFramePlaceUnderLimitAllowedAndTracked() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ITEM_FRAME, 2);
        ibc.incrementEntity(Environment.NORMAL, EntityType.ITEM_FRAME);
        ItemFrame frame = mockItemFrame();

        Player player = mock(Player.class);
        when(player.isOp()).thenReturn(false);
        when(player.hasPermission(anyString())).thenReturn(false);

        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        HangingPlaceEvent event = new HangingPlaceEvent(frame, player, block, BlockFace.SOUTH, EquipmentSlot.HAND, null);

        ell.onBlock(event);
        assertFalse(event.isCancelled());

        // MONITOR-priority tracker counts the placed frame
        ell.onHangingPlaceTrack(event);
        assertEquals(2, ibc.getEntityCount(Environment.NORMAL, EntityType.ITEM_FRAME));
    }

    @Test
    void testItemFrameRemoveDecrements() throws Exception {
        ItemFrame frame = mockItemFrame();
        entityIslandMap().put(frame.getUniqueId(), "test-island-id");
        ibc.incrementEntity(Environment.NORMAL, EntityType.ITEM_FRAME);
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.ITEM_FRAME);

        // Frame popped off the wall (dropped as an item) — must decrement like any removal
        ell.onEntityRemove(new EntityRemoveEvent(frame, EntityRemoveEvent.Cause.DROP));

        assertEquals(before - 1, ibc.getEntityCount(Environment.NORMAL, EntityType.ITEM_FRAME));
        assertFalse(entityIslandMap().containsKey(frame.getUniqueId()));
    }

    private ItemFrame mockItemFrame() {
        ItemFrame frame = withPdc(mock(ItemFrame.class));
        when(frame.getType()).thenReturn(EntityType.ITEM_FRAME);
        when(frame.getLocation()).thenReturn(location);
        when(frame.getWorld()).thenReturn(world);
        when(frame.getUniqueId()).thenReturn(UUID.randomUUID());
        when(frame.isInWorld()).thenReturn(true);
        return frame;
    }

    // --- Limit message cooldown tests ---

    /** Put a player next to every spawn. */
    private Player nearbyPlayer() {
        Player p = mock(Player.class);
        when(p.getUniqueId()).thenReturn(UUID.randomUUID());
        setNearby(p);
        return p;
    }

    private void setNearby(Player... players) {
        when(world.getNearbyEntities(any(Location.class), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(List.of(players));
    }

    /** Try to spawn an entity whose limit is 0 and run the task that tells nearby players. */
    private void spawnAtLimit(EntityType type, SpawnReason reason) {
        ibc.setEntityLimit(Environment.NORMAL, type, 0);
        CreatureSpawnEvent event = new CreatureSpawnEvent(mockEntity(type, location), reason);
        ell.onCreatureSpawn(event);
        assertTrue(event.isCancelled());
        MockBukkit.getMock().getScheduler().performOneTick();
    }

    private void verifyMessages(Player player, int count) {
        // The notifier is a mock, so BentoBox's own 4 second throttle plays no part here
        verify(addon.getPlugin().getNotifier(), times(count)).notify(
                argThat(u -> u != null && player.getUniqueId().equals(u.getUniqueId())), anyString());
    }

    @ParameterizedTest
    @EnumSource(value = SpawnReason.class, names = { "RAID", "TRIAL_SPAWNER", "DISPENSE_EGG" })
    void testCooldownSuppressesRepeatFromAutomaticSpawn(SpawnReason reason) {
        Player p = nearbyPlayer();
        spawnAtLimit(EntityType.ZOMBIE, reason);
        spawnAtLimit(EntityType.ZOMBIE, reason);
        verifyMessages(p, 1);
        // The inventory is still refreshed when the message is suppressed
        verify(p, times(2)).updateInventory();
    }

    @Test
    void testCooldownZeroSendsEveryMessage() {
        addon.getConfig().set("limit-message-cooldown", 0);
        Settings noCooldown = new Settings(addon);
        when(addon.getSettings()).thenReturn(noCooldown);
        Player p = nearbyPlayer();
        spawnAtLimit(EntityType.ZOMBIE, SpawnReason.RAID);
        spawnAtLimit(EntityType.ZOMBIE, SpawnReason.RAID);
        verifyMessages(p, 2);
    }

    @Test
    void testCooldownIsPerLimit() {
        Player p = nearbyPlayer();
        spawnAtLimit(EntityType.ZOMBIE, SpawnReason.RAID);
        spawnAtLimit(EntityType.WITCH, SpawnReason.RAID);
        verifyMessages(p, 2);
    }

    @Test
    void testCooldownIsPerPlayer() {
        Player first = nearbyPlayer();
        spawnAtLimit(EntityType.ZOMBIE, SpawnReason.RAID);
        Player second = mock(Player.class);
        when(second.getUniqueId()).thenReturn(UUID.randomUUID());
        setNearby(first, second);
        spawnAtLimit(EntityType.ZOMBIE, SpawnReason.RAID);
        verifyMessages(first, 1);
        verifyMessages(second, 1);
    }

    @Test
    void testCooldownIsPerIsland() {
        Player p = nearbyPlayer();
        spawnAtLimit(EntityType.ZOMBIE, SpawnReason.RAID);
        when(island.getUniqueId()).thenReturn("other-island-id");
        spawnAtLimit(EntityType.ZOMBIE, SpawnReason.RAID);
        verifyMessages(p, 2);
    }

    @ParameterizedTest
    @EnumSource(value = SpawnReason.class, names = { "BUILD_WITHER", "BUILD_SNOWMAN", "BUILD_IRONGOLEM",
            "BUILD_COPPERGOLEM", "MOUNT", "SPAWNER_EGG", "BUCKET", "SHEARED", "DUPLICATION" })
    void testPlayerActionAlwaysGetsMessage(SpawnReason reason) {
        Player p = nearbyPlayer();
        // An automatic spawn at the same limit must not hide the player's own message
        spawnAtLimit(EntityType.ZOMBIE, SpawnReason.RAID);
        spawnAtLimit(EntityType.ZOMBIE, reason);
        spawnAtLimit(EntityType.ZOMBIE, reason);
        verifyMessages(p, 3);
    }

    @Test
    void testArmorStandAlwaysGetsMessage() {
        Player p = nearbyPlayer();
        spawnAtLimit(EntityType.ARMOR_STAND, SpawnReason.DEFAULT);
        spawnAtLimit(EntityType.ARMOR_STAND, SpawnReason.DEFAULT);
        verifyMessages(p, 2);
    }

    @Test
    void testVehicleAlwaysGetsMessage() {
        Player p = nearbyPlayer();
        ibc.setEntityLimit(Environment.NORMAL, EntityType.MINECART, 0);
        Minecart minecart = withPdc(mock(Minecart.class));
        when(minecart.getType()).thenReturn(EntityType.MINECART);
        when(minecart.getLocation()).thenReturn(location);
        when(minecart.getWorld()).thenReturn(world);
        when(minecart.getUniqueId()).thenReturn(UUID.randomUUID());
        for (int i = 0; i < 2; i++) {
            ell.onMinecart(new VehicleCreateEvent(minecart));
            MockBukkit.getMock().getScheduler().performOneTick();
        }
        verifyMessages(p, 2);
    }

    @Test
    void testBreedingByPlayerAlwaysGetsMessage() {
        Player p = nearbyPlayer();
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CHICKEN, 0);
        for (int i = 0; i < 2; i++) {
            ell.onBreed(new EntityBreedEvent(mockChicken(), mockChicken(), mockChicken(), p, null, 0));
            MockBukkit.getMock().getScheduler().performOneTick();
        }
        verifyMessages(p, 2);
    }

    @Test
    void testCopperChestLimitAlwaysGetsMessage() {
        Player p = nearbyPlayer();
        when(bll.getCopperChestMaterial()).thenReturn(Material.COPPER_CHEST);
        when(bll.checkBlockLimit(any(Location.class), any())).thenReturn(1);
        for (int i = 0; i < 2; i++) {
            ell.onCreatureSpawn(new CreatureSpawnEvent(mockEntity(EntityType.COPPER_GOLEM, location),
                    SpawnReason.BUILD_COPPERGOLEM));
            MockBukkit.getMock().getScheduler().performOneTick();
        }
        verifyMessages(p, 2);
    }

    @Test
    void testGroupLimitMessageNamesTheGroupAndLimit() {
        when(addon.getPlugin().getLocalesManager().get(any(), eq("entity-limits.hit-limit")))
                .thenReturn("[entity] limited to [number]");
        EntityGroup monsters = new EntityGroup("Monsters", Set.of(EntityType.ZOMBIE), 0, Material.BARRIER);
        addon.getSettings().getGroupLimits().put(EntityType.ZOMBIE, new ArrayList<>(List.of(monsters)));
        ibc.setEntityGroupLimit(Environment.NORMAL, "Monsters", 0);
        nearbyPlayer();
        CreatureSpawnEvent event = new CreatureSpawnEvent(mockEntity(EntityType.ZOMBIE, location), SpawnReason.RAID);

        ell.onCreatureSpawn(event);
        MockBukkit.getMock().getScheduler().performOneTick();

        assertTrue(event.isCancelled());
        verify(addon.getPlugin().getNotifier()).notify(any(),
                argThat(m -> m.startsWith("Monsters (") && m.endsWith(") limited to 0")));
    }

    // --- Entity group limit tests ---

    @Test
    void testEntityGroupLimitBlocksSpawnWhenGroupFull() {
        // Create a custom group "testanimals" covering CHICKEN and COW with limit 2
        EntityGroup testGroup = new EntityGroup("testanimals", Set.of(EntityType.CHICKEN, EntityType.COW), 2, Material.BARRIER);
        Settings settings = addon.getSettings();
        // Add to entity type → group lookup
        settings.getGroupLimits().put(EntityType.CHICKEN, new ArrayList<>(List.of(testGroup)));
        settings.getGroupLimits().put(EntityType.COW, new ArrayList<>(List.of(testGroup)));
        // Also add the per-environment limit for the group (via reflection since we can't directly access the map)
        try {
            java.lang.reflect.Field envGroupLimitsField = Settings.class.getDeclaredField("envGroupLimits");
            envGroupLimitsField.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<Environment, java.util.Map<String, Integer>> envGroupLimits =
                    (java.util.Map<Environment, java.util.Map<String, Integer>>) envGroupLimitsField.get(settings);
            envGroupLimits.computeIfAbsent(Environment.NORMAL, k -> new java.util.HashMap<>())
                    .put("testanimals", 2);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new RuntimeException(e);
        }

        // Pre-fill with 2 entities in the group (1 CHICKEN + 1 COW)
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);
        ibc.incrementEntity(Environment.NORMAL, EntityType.COW);

        // Try to spawn another CHICKEN
        LivingEntity newChicken = mockEntity(EntityType.CHICKEN, location);
        CreatureSpawnEvent event = new CreatureSpawnEvent(newChicken, SpawnReason.NATURAL);

        ell.onCreatureSpawn(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void testEntityGroupLimitAllowsSpawnWhenGroupUnderLimit() {
        // Create a custom group "testanimals" covering CHICKEN and COW with limit 3
        EntityGroup testGroup = new EntityGroup("testanimals", Set.of(EntityType.CHICKEN, EntityType.COW), 3, Material.BARRIER);
        Settings settings = addon.getSettings();
        settings.getGroupLimits().put(EntityType.CHICKEN, new ArrayList<>(List.of(testGroup)));
        settings.getGroupLimits().put(EntityType.COW, new ArrayList<>(List.of(testGroup)));

        // Pre-fill with 2 entities in the group (under limit of 3)
        LivingEntity chickenEntity = mockEntity(EntityType.CHICKEN, location);
        LivingEntity cowEntity = mockEntity(EntityType.COW, location);
        List<Entity> entities = new ArrayList<>();
        entities.add(chickenEntity);
        entities.add(cowEntity);
        when(world.getNearbyEntities(any())).thenReturn(entities);

        // Try to spawn a COW (group count = 2, limit = 3 → allowed)
        LivingEntity newCow = mockEntity(EntityType.COW, location);
        CreatureSpawnEvent event = new CreatureSpawnEvent(newCow, SpawnReason.NATURAL);

        ell.onCreatureSpawn(event);

        assertFalse(event.isCancelled());
    }

    // --- EntityAddToWorldEvent / restart-drift tests (#270) ---

    @Test
    void testEntityAddToWorldPopulatesMapForLoadedEntity() throws Exception {
        LivingEntity enderman = mockEntity(EntityType.ENDERMAN, location);
        EntityAddToWorldEvent event = new EntityAddToWorldEvent(enderman, world);

        ell.onEntityAddToWorld(event);

        assertEquals("test-island-id", entityIslandMap().get(enderman.getUniqueId()));
    }

    @Test
    void testEntityAddToWorldIgnoresNonTrackedEntity() throws Exception {
        // A projectile/item is neither LivingEntity, Vehicle nor Hanging — never mapped, no lookup.
        Entity arrow = withPdc(mock(Entity.class));
        when(arrow.getType()).thenReturn(EntityType.ARROW);
        when(arrow.getUniqueId()).thenReturn(UUID.randomUUID());
        EntityAddToWorldEvent event = new EntityAddToWorldEvent(arrow, world);

        ell.onEntityAddToWorld(event);

        assertTrue(entityIslandMap().isEmpty());
        verify(islandsManager, never()).getIslandAt(any(Location.class));
    }

    @Test
    void testEntityAddToWorldIgnoresPlayer() throws Exception {
        // Players pass the LivingEntity filter but EntityRemoveEvent never fires for them,
        // so mapping them would leak entries — they must be skipped entirely.
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getLocation()).thenReturn(location);
        when(player.getWorld()).thenReturn(world);
        EntityAddToWorldEvent event = new EntityAddToWorldEvent(player, world);

        ell.onEntityAddToWorld(event);

        assertTrue(entityIslandMap().isEmpty());
        verify(islandsManager, never()).getIslandAt(any(Location.class));
    }

    @Test
    void testEntityAddToWorldOutsideGameModeWorldIgnored() throws Exception {
        when(addon.inGameModeWorld(world)).thenReturn(false);
        LivingEntity enderman = mockEntity(EntityType.ENDERMAN, location);
        EntityAddToWorldEvent event = new EntityAddToWorldEvent(enderman, world);

        ell.onEntityAddToWorld(event);

        assertTrue(entityIslandMap().isEmpty());
    }

    @Test
    void testEntityAddToWorldOnSpawnIslandNotMapped() throws Exception {
        when(island.isSpawn()).thenReturn(true);
        LivingEntity enderman = mockEntity(EntityType.ENDERMAN, location);
        EntityAddToWorldEvent event = new EntityAddToWorldEvent(enderman, world);

        ell.onEntityAddToWorld(event);

        assertTrue(entityIslandMap().isEmpty());
    }

    @Test
    void testEntityAddToWorldSkipsAlreadyMappedEntity() throws Exception {
        LivingEntity enderman = mockEntity(EntityType.ENDERMAN, location);
        entityIslandMap().put(enderman.getUniqueId(), "existing-island");
        EntityAddToWorldEvent event = new EntityAddToWorldEvent(enderman, world);

        ell.onEntityAddToWorld(event);

        // Mapping is untouched and no redundant getIslandAt lookup is performed.
        assertEquals("existing-island", entityIslandMap().get(enderman.getUniqueId()));
        verify(islandsManager, never()).getIslandAt(any(Location.class));
    }

    @Test
    void testEntityRemoveUnloadEvictsMappingWithoutDecrement() throws Exception {
        LivingEntity enderman = mockEntity(EntityType.ENDERMAN, location);
        entityIslandMap().put(enderman.getUniqueId(), "test-island-id");
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN);

        ell.onEntityRemove(new EntityRemoveEvent(enderman, EntityRemoveEvent.Cause.UNLOAD));

        // Mapping dropped so it can't leak, but the count is untouched — the entity is still alive,
        // just unloaded with its chunk; onEntityAddToWorld re-populates it on reload.
        assertFalse(entityIslandMap().containsKey(enderman.getUniqueId()));
        assertEquals(before, ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN));
    }

    @Test
    void testReloadedEntityDecrementsWhenItDiesOffIsland() throws Exception {
        // Simulate a restart: the in-memory map starts empty and the entity is reloaded from a chunk.
        LivingEntity enderman = mockEntity(EntityType.ENDERMAN, location);
        ell.onEntityAddToWorld(new EntityAddToWorldEvent(enderman, world));
        assertEquals("test-island-id", entityIslandMap().get(enderman.getUniqueId()));

        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN);

        // It wanders off the island and dies there, so getIslandAt no longer resolves an island.
        Location offIsland = mock(Location.class);
        when(offIsland.getWorld()).thenReturn(world);
        when(islandsManager.getIslandAt(offIsland)).thenReturn(Optional.empty());
        when(enderman.getLocation()).thenReturn(offIsland);

        ell.onEntityRemove(new EntityRemoveEvent(enderman, EntityRemoveEvent.Cause.DEATH));

        // The cached mapping lets the decrement happen even though the death was off-island —
        // before #270 this entry was lost on restart and the count drifted upward.
        assertEquals(before - 1, ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN));
        assertFalse(entityIslandMap().containsKey(enderman.getUniqueId()));
    }

    @Test
    void testRemoveOfNeverSpawnedEntityDoesNotDecrement() {
        // A spawn cancelled by onCreatureSpawn at the limit is discarded by Paper without an
        // EntityRemoveEvent. If the spawning plugin (e.g. Greenhouses) then calls remove() on the
        // discarded object, Paper fires EntityRemoveEvent(PLUGIN) anyway. The entity was never
        // counted, so it must not be decremented — otherwise the count drifts below the real
        // population and the next spawn is let through the limit.
        LivingEntity ghost = mockEntity(EntityType.ENDERMAN, location);
        when(ghost.isInWorld()).thenReturn(false);
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN);

        ell.onEntityRemove(new EntityRemoveEvent(ghost, EntityRemoveEvent.Cause.PLUGIN));

        assertEquals(before, ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN));
        verify(bll, never()).decrementEntity(anyString(), any(Environment.class), any(EntityType.class));
    }

    @Test
    void testRemoveOfNeverSpawnedEntityClearsStaleMapping() throws Exception {
        // Defensive: even if a mapping somehow exists for an entity that is not in the world,
        // do not decrement, but do drop the mapping so it cannot leak.
        LivingEntity ghost = mockEntity(EntityType.ENDERMAN, location);
        when(ghost.isInWorld()).thenReturn(false);
        entityIslandMap().put(ghost.getUniqueId(), "test-island-id");
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN);

        ell.onEntityRemove(new EntityRemoveEvent(ghost, EntityRemoveEvent.Cause.PLUGIN));

        assertEquals(before, ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN));
        assertFalse(entityIslandMap().containsKey(ghost.getUniqueId()));
    }

    @Test
    void testRemoveOfInWorldEntityStillDecrementsViaFallback() {
        // An entity that is in the world but not in the map (loaded before the listener existed)
        // still decrements through the getIslandAt fallback.
        LivingEntity enderman = mockEntity(EntityType.ENDERMAN, location);
        when(islandsManager.getIslandAt(location)).thenReturn(Optional.of(island));
        when(island.getUniqueId()).thenReturn("test-island-id");
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN);

        ell.onEntityRemove(new EntityRemoveEvent(enderman, EntityRemoveEvent.Cause.DEATH));

        assertEquals(before - 1, ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN));
    }

    // --- EntityDeathEvent: decrement on death, not on body removal ---

    private EntityDeathEvent death(LivingEntity entity) {
        return new EntityDeathEvent(entity, mock(DamageSource.class), new ArrayList<>());
    }

    @Test
    void testDeathDecrementsWithoutRemoveEvent() throws Exception {
        // A mob stacker kills one stack member, spawns a replacement for the rest of the stack and
        // clears the body in a way that fires no EntityRemoveEvent. The death alone must decrement,
        // or every kill leaves the count one higher.
        LivingEntity skeleton = mockEntity(EntityType.ENDERMAN, location);
        entityIslandMap().put(skeleton.getUniqueId(), "test-island-id");
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN);

        ell.onEntityDeath(death(skeleton));

        assertEquals(before - 1, ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN));
        assertFalse(entityIslandMap().containsKey(skeleton.getUniqueId()));
    }

    @Test
    void testDeathThenBodyRemovalDecrementsOnce() throws Exception {
        LivingEntity enderman = mockEntity(EntityType.ENDERMAN, location);
        when(islandsManager.getIslandAt(location)).thenReturn(Optional.of(island));
        when(island.getUniqueId()).thenReturn("test-island-id");
        entityIslandMap().put(enderman.getUniqueId(), "test-island-id");
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN);

        ell.onEntityDeath(death(enderman));
        // The death animation ends and the body is removed; the entity is dead (health 0)
        when(enderman.isDead()).thenReturn(true);
        ell.onEntityRemove(new EntityRemoveEvent(enderman, EntityRemoveEvent.Cause.DEATH));

        assertEquals(before - 1, ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN));
    }

    @Test
    void testRemovalWithoutDeathStillDecrements() throws Exception {
        // A slime eaten by a frog is removed with cause DEATH but never dies (no EntityDeathEvent);
        // it still has health, which is how the removal knows to decrement it
        LivingEntity slime = mockEntity(EntityType.ENDERMAN, location);
        entityIslandMap().put(slime.getUniqueId(), "test-island-id");
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN);

        ell.onEntityRemove(new EntityRemoveEvent(slime, EntityRemoveEvent.Cause.DEATH));

        assertEquals(before - 1, ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN));
    }

    @Test
    void testExemptEntityDeathDoesNotDecrement() {
        LivingEntity enderman = exempt(mockEntity(EntityType.ENDERMAN, location));
        int before = ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN);

        ell.onEntityDeath(death(enderman));

        assertEquals(before, ibc.getEntityCount(Environment.NORMAL, EntityType.ENDERMAN));
        verify(bll, never()).decrementEntity(anyString(), any(Environment.class), any(EntityType.class));
    }

    @Test
    void testPlayerDeathDoesNotDecrement() {
        Player player = withPdc(mock(Player.class));
        when(player.getWorld()).thenReturn(world);

        ell.onEntityDeath(death(player));

        verify(bll, never()).decrementEntity(anyString(), any(Environment.class), any(EntityType.class));
    }

    // --- EntityPortalEvent / phantom-count tests ---

    @Test
    void testEntityPortalTransfersCountBetweenEnvironments() throws Exception {
        Location netherLoc = mockNetherLocation();
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);

        ell.onEntityPortal(new EntityPortalEvent(chicken, location, netherLoc));

        assertEquals(0, ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN));
        assertEquals(1, ibc.getEntityCount(Environment.NETHER, EntityType.CHICKEN));
        assertEquals("test-island-id", entityIslandMap().get(chicken.getUniqueId()));
    }

    @Test
    void testPortaledEntityDeathStillDecrements() throws Exception {
        // Regression: Paper never fires an EntityRemoveEvent for the dimension change itself
        // (RemovalReason.CHANGED_DIMENSION has a null Bukkit cause), so the old justPortaled
        // guard was never consumed and instead swallowed the entity's real death decrement,
        // leaving a phantom count in the destination environment.
        Location netherLoc = mockNetherLocation();
        World nether = netherLoc.getWorld();
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);
        ell.onEntityPortal(new EntityPortalEvent(chicken, location, netherLoc));
        assertEquals(1, ibc.getEntityCount(Environment.NETHER, EntityType.CHICKEN));

        // The entity now lives in the nether and dies there.
        when(chicken.getWorld()).thenReturn(nether);
        when(chicken.getLocation()).thenReturn(netherLoc);
        ell.onEntityRemove(new EntityRemoveEvent(chicken, EntityRemoveEvent.Cause.DEATH));

        assertEquals(0, ibc.getEntityCount(Environment.NETHER, EntityType.CHICKEN));
        assertFalse(entityIslandMap().containsKey(chicken.getUniqueId()));
    }

    @Test
    void testRoundTripPortalThenDeathLeavesNoPhantomCount() {
        // The reported symptom: a mob portals to the nether, comes back, and dies in the
        // overworld — the overworld count must return to zero, not stick at a phantom 1.
        Location netherLoc = mockNetherLocation();
        World nether = netherLoc.getWorld();
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);

        ell.onEntityPortal(new EntityPortalEvent(chicken, location, netherLoc));
        when(chicken.getWorld()).thenReturn(nether);
        when(chicken.getLocation()).thenReturn(netherLoc);
        ell.onEntityPortal(new EntityPortalEvent(chicken, netherLoc, location));
        when(chicken.getWorld()).thenReturn(world);
        when(chicken.getLocation()).thenReturn(location);

        ell.onEntityRemove(new EntityRemoveEvent(chicken, EntityRemoveEvent.Cause.DEATH));

        assertEquals(0, ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN));
        assertEquals(0, ibc.getEntityCount(Environment.NETHER, EntityType.CHICKEN));
    }

    @Test
    void testEntityPortalDecrementsMappedIslandWhenOffIsland() throws Exception {
        // An entity wanders off its island (or stands in a portal outside the protection range),
        // so getIslandAt no longer resolves the island it was counted on. The cached mapping must
        // still drive the source decrement, otherwise the count drifts.
        Location netherLoc = mockNetherLocation();
        LivingEntity chicken = mockEntity(EntityType.CHICKEN, location);
        entityIslandMap().put(chicken.getUniqueId(), "test-island-id");
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);

        Location offIsland = mock(Location.class);
        when(offIsland.getWorld()).thenReturn(world);
        when(islandsManager.getIslandAt(offIsland)).thenReturn(Optional.empty());
        when(chicken.getLocation()).thenReturn(offIsland);

        ell.onEntityPortal(new EntityPortalEvent(chicken, offIsland, netherLoc));

        assertEquals(0, ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN));
        assertEquals(1, ibc.getEntityCount(Environment.NETHER, EntityType.CHICKEN));
        assertEquals("test-island-id", entityIslandMap().get(chicken.getUniqueId()));
    }

    private Location mockNetherLocation() {
        World nether = mock(World.class);
        when(nether.getEnvironment()).thenReturn(Environment.NETHER);
        when(addon.inGameModeWorld(nether)).thenReturn(true);
        Location netherLoc = mock(Location.class);
        when(netherLoc.getWorld()).thenReturn(nether);
        return netherLoc;
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, String> entityIslandMap() throws Exception {
        Field f = EntityLimitListener.class.getDeclaredField("entityIslandMap");
        f.setAccessible(true);
        return (Map<UUID, String>) f.get(ell);
    }

    // --- Exempt entity (Limits.EXEMPT_KEY) tests ---

    @Test
    void testExemptCreatureSpawnAtLimitNotCancelledOrCounted() throws Exception {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CHICKEN, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);
        LivingEntity chicken = exempt(mockEntity(EntityType.CHICKEN, location));
        CreatureSpawnEvent event = new CreatureSpawnEvent(chicken, SpawnReason.CUSTOM);

        ell.onCreatureSpawn(event);
        ell.onCreatureSpawnTrack(event);

        assertFalse(event.isCancelled());
        assertEquals(1, ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN));
        assertFalse(entityIslandMap().containsKey(chicken.getUniqueId()));
    }

    @Test
    void testExemptSpawnDoesNotBypassGroupLimitForOthers() throws Exception {
        EntityGroup group = new EntityGroup("birds", Set.of(EntityType.CHICKEN), 1, Material.BARRIER);
        Settings settings = addon.getSettings();
        settings.getGroupLimits().put(EntityType.CHICKEN, new ArrayList<>(List.of(group)));
        Field envGroupLimitsField = Settings.class.getDeclaredField("envGroupLimits");
        envGroupLimitsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Environment, Map<String, Integer>> envGroupLimits =
                (Map<Environment, Map<String, Integer>>) envGroupLimitsField.get(settings);
        envGroupLimits.computeIfAbsent(Environment.NORMAL, k -> new HashMap<>()).put("birds", 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);

        CreatureSpawnEvent exemptEvent = new CreatureSpawnEvent(exempt(mockEntity(EntityType.CHICKEN, location)),
                SpawnReason.CUSTOM);
        ell.onCreatureSpawn(exemptEvent);
        CreatureSpawnEvent normalEvent = new CreatureSpawnEvent(mockEntity(EntityType.CHICKEN, location),
                SpawnReason.NATURAL);
        ell.onCreatureSpawn(normalEvent);

        assertFalse(exemptEvent.isCancelled());
        assertTrue(normalEvent.isCancelled());
    }

    @Test
    void testExemptEntityRemoveDoesNotDecrement() {
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);
        LivingEntity chicken = exempt(mockEntity(EntityType.CHICKEN, location));

        ell.onEntityRemove(new EntityRemoveEvent(chicken, EntityRemoveEvent.Cause.DEATH));

        assertEquals(1, ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN));
    }

    @Test
    void testExemptEntityPortalChangesNoCounts() {
        Location netherLoc = mockNetherLocation();
        ibc.incrementEntity(Environment.NORMAL, EntityType.CHICKEN);
        LivingEntity chicken = exempt(mockEntity(EntityType.CHICKEN, location));

        ell.onEntityPortal(new EntityPortalEvent(chicken, location, netherLoc));

        assertEquals(1, ibc.getEntityCount(Environment.NORMAL, EntityType.CHICKEN));
        assertEquals(0, ibc.getEntityCount(Environment.NETHER, EntityType.CHICKEN));
    }

    @Test
    void testExemptEntityAddToWorldNotMapped() throws Exception {
        LivingEntity chicken = exempt(mockEntity(EntityType.CHICKEN, location));

        ell.onEntityAddToWorld(new EntityAddToWorldEvent(chicken, world));

        assertFalse(entityIslandMap().containsKey(chicken.getUniqueId()));
    }

    @Test
    void testExemptVehicleAtLimitNotCancelledOrCounted() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.MINECART, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.MINECART);
        Minecart minecart = exempt(withPdc(mock(Minecart.class)));
        when(minecart.getType()).thenReturn(EntityType.MINECART);
        when(minecart.getLocation()).thenReturn(location);
        when(minecart.getWorld()).thenReturn(world);
        when(minecart.getUniqueId()).thenReturn(UUID.randomUUID());
        VehicleCreateEvent event = new VehicleCreateEvent(minecart);

        ell.onMinecart(event);
        ell.onVehicleCreateTrack(event);

        assertFalse(event.isCancelled());
        assertEquals(1, ibc.getEntityCount(Environment.NORMAL, EntityType.MINECART));
    }

    @Test
    void testExemptHangingPlaceAtLimitNotCancelledOrCounted() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.PAINTING, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.PAINTING);
        Painting painting = exempt(withPdc(mock(Painting.class)));
        when(painting.getType()).thenReturn(EntityType.PAINTING);
        when(painting.getLocation()).thenReturn(location);
        when(painting.getWorld()).thenReturn(world);
        when(painting.getUniqueId()).thenReturn(UUID.randomUUID());
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        HangingPlaceEvent event = new HangingPlaceEvent(painting, mock(Player.class), block, BlockFace.SOUTH,
                EquipmentSlot.HAND, null);

        ell.onBlock(event);
        ell.onHangingPlaceTrack(event);

        assertFalse(event.isCancelled());
        assertEquals(1, ibc.getEntityCount(Environment.NORMAL, EntityType.PAINTING));
    }

    // --- Place-only entities, e.g. cushions (#307) ---

    @Test
    void testCushionPlaceAtLimitCancels() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CUSHION, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CUSHION);
        EntityPlaceEvent event = placeEvent(mockPlaced(EntityType.CUSHION), placingPlayer(false));

        ell.onEntityPlace(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void testCushionPlaceUnderLimitIsCounted() throws Exception {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CUSHION, 2);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CUSHION);
        Entity entity = mockPlaced(EntityType.CUSHION);
        EntityPlaceEvent event = placeEvent(entity, placingPlayer(false));

        ell.onEntityPlace(event);
        ell.onEntityPlaceTrack(event);

        assertFalse(event.isCancelled());
        assertEquals(2, ibc.getEntityCount(Environment.NORMAL, EntityType.CUSHION));
        assertEquals("test-island-id", entityIslandMap().get(entity.getUniqueId()));
    }

    @Test
    void testCushionPlaceOpPlayerBypasses() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CUSHION, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CUSHION);
        EntityPlaceEvent event = placeEvent(mockPlaced(EntityType.CUSHION), placingPlayer(true));

        ell.onEntityPlace(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void testCushionPlaceWithoutPlayerAtLimitCancels() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CUSHION, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CUSHION);
        EntityPlaceEvent event = placeEvent(mockPlaced(EntityType.CUSHION), null);

        ell.onEntityPlace(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void testExemptCushionPlaceAtLimitNotCancelledOrCounted() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.CUSHION, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.CUSHION);
        EntityPlaceEvent event = placeEvent(exempt(mockPlaced(EntityType.CUSHION)), placingPlayer(false));

        ell.onEntityPlace(event);
        ell.onEntityPlaceTrack(event);

        assertFalse(event.isCancelled());
        assertEquals(1, ibc.getEntityCount(Environment.NORMAL, EntityType.CUSHION));
    }

    @Test
    void testArmorStandPlaceLeftToCreatureSpawn() {
        // Armor stands also fire CreatureSpawnEvent, which limits and counts them. Handling the
        // place event too would count each one twice.
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ARMOR_STAND, 1);
        ibc.incrementEntity(Environment.NORMAL, EntityType.ARMOR_STAND);
        ArmorStand stand = withPdc(mock(ArmorStand.class));
        when(stand.getType()).thenReturn(EntityType.ARMOR_STAND);
        when(stand.getLocation()).thenReturn(location);
        when(stand.getWorld()).thenReturn(world);
        EntityPlaceEvent event = placeEvent(stand, placingPlayer(false));

        ell.onEntityPlace(event);
        ell.onEntityPlaceTrack(event);

        assertFalse(event.isCancelled());
        assertEquals(1, ibc.getEntityCount(Environment.NORMAL, EntityType.ARMOR_STAND));
    }

    @Test
    void testEntityAddToWorldMapsLoadedCushion() throws Exception {
        Entity entity = mockPlaced(EntityType.CUSHION);

        ell.onEntityAddToWorld(new EntityAddToWorldEvent(entity, world));

        assertEquals("test-island-id", entityIslandMap().get(entity.getUniqueId()));
    }

    private Entity mockPlaced(EntityType type) {
        Entity entity = withPdc(mock(Entity.class));
        when(entity.getType()).thenReturn(type);
        when(entity.getLocation()).thenReturn(location);
        when(entity.getWorld()).thenReturn(world);
        when(entity.getUniqueId()).thenReturn(UUID.randomUUID());
        return entity;
    }

    private static Player placingPlayer(boolean op) {
        Player player = mock(Player.class);
        when(player.isOp()).thenReturn(op);
        when(player.hasPermission(anyString())).thenReturn(false);
        return player;
    }

    private EntityPlaceEvent placeEvent(Entity entity, Player player) {
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        return new EntityPlaceEvent(entity, player, block, BlockFace.UP, EquipmentSlot.HAND);
    }

    // --- helper methods ---

    /** Tag an entity with {@link Limits#EXEMPT_KEY}, as a plugin would in its spawn consumer. */
    private static <T extends Entity> T exempt(T entity) {
        entity.getPersistentDataContainer().set(Limits.EXEMPT_KEY, PersistentDataType.BYTE, (byte) 1);
        return entity;
    }

    /** Give a mocked entity a real, empty persistent data container, as every Paper entity has. */
    private static <T extends Entity> T withPdc(T entity) {
        when(entity.getPersistentDataContainer()).thenReturn(new PersistentDataContainerMock());
        return entity;
    }

    private LivingEntity mockEntity(EntityType type, Location location) {
        LivingEntity entity = withPdc(mock(LivingEntity.class));
        when(entity.getType()).thenReturn(type);
        when(entity.getLocation()).thenReturn(location);
        when(entity.getWorld()).thenReturn(world);
        when(entity.getUniqueId()).thenReturn(UUID.randomUUID());
        when(entity.isInWorld()).thenReturn(true);
        return entity;
    }

    private Chicken mockChicken() {
        Chicken chicken = withPdc(mock(Chicken.class));
        when(chicken.getType()).thenReturn(EntityType.CHICKEN);
        when(chicken.getLocation()).thenReturn(location);
        when(chicken.getWorld()).thenReturn(world);
        when(chicken.getUniqueId()).thenReturn(UUID.randomUUID());
        when(chicken.isInWorld()).thenReturn(true);
        return chicken;
    }

    private Villager mockVillager() {
        Villager villager = withPdc(mock(Villager.class));
        when(villager.getType()).thenReturn(EntityType.VILLAGER);
        when(villager.getLocation()).thenReturn(location);
        when(villager.getWorld()).thenReturn(world);
        when(villager.getUniqueId()).thenReturn(UUID.randomUUID());
        when(villager.isInWorld()).thenReturn(true);
        return villager;
    }

    // --- Golem / snowman block-removal tests (#127) ---

    @Test
    void testDetectIronGolemRemovesAllBlocksWhenSpawnedAtBody() throws Exception {
        grid = new HashMap<>();
        Block base = setBlock(0, 64, 0, Material.IRON_BLOCK);
        Block body = setBlock(0, 65, 0, Material.IRON_BLOCK);
        Block head = setBlock(0, 66, 0, Material.CARVED_PUMPKIN);
        Block arm1 = setBlock(0, 65, -1, Material.IRON_BLOCK); // NORTH
        Block arm2 = setBlock(0, 65, 1, Material.IRON_BLOCK); // SOUTH

        // Vanilla can spawn the golem at the BODY block; the old base-anchored search missed
        // everything except the spawn block, leaving the base, arms and pumpkin behind (#127).
        invokeDetect("detectIronGolem", spawnAt(body));

        for (Block b : List.of(base, body, head, arm1, arm2)) {
            verify(bll).removeBlock(b);
            verify(b).setType(Material.AIR);
        }
    }

    @Test
    void testDetectIronGolemRemovesAllBlocksWhenSpawnedAtBase() throws Exception {
        grid = new HashMap<>();
        Block base = setBlock(0, 64, 0, Material.IRON_BLOCK);
        Block body = setBlock(0, 65, 0, Material.IRON_BLOCK);
        Block head = setBlock(0, 66, 0, Material.CARVED_PUMPKIN);
        Block arm1 = setBlock(1, 65, 0, Material.IRON_BLOCK); // EAST
        Block arm2 = setBlock(-1, 65, 0, Material.IRON_BLOCK); // WEST

        invokeDetect("detectIronGolem", spawnAt(base));

        for (Block b : List.of(base, body, head, arm1, arm2)) {
            verify(bll).removeBlock(b);
            verify(b).setType(Material.AIR);
        }
    }

    @Test
    void testDetectSnowmanRemovesAllBlocks() throws Exception {
        grid = new HashMap<>();
        Block base = setBlock(0, 64, 0, Material.SNOW_BLOCK);
        Block body = setBlock(0, 65, 0, Material.SNOW_BLOCK);
        Block head = setBlock(0, 66, 0, Material.JACK_O_LANTERN);

        invokeDetect("detectSnowman", spawnAt(body));

        for (Block b : List.of(base, body, head)) {
            verify(bll).removeBlock(b);
            verify(b).setType(Material.AIR);
        }
    }

    @Test
    void testDetectIronGolemLeavesUnrelatedBlocksAlone() throws Exception {
        grid = new HashMap<>();
        // A lone iron block with no pumpkin is not a golem — nothing may be erased.
        Block stray = setBlock(0, 65, 0, Material.IRON_BLOCK);

        invokeDetect("detectIronGolem", spawnAt(stray));

        verify(stray, never()).setType(Material.AIR);
        verify(bll, never()).removeBlock(any(Block.class));
    }

    @Test
    void testDetectIronGolemUpsideDownRemovesAllBlocks() throws Exception {
        grid = new HashMap<>();
        // Vanilla accepts an upside-down golem (pumpkin at the bottom) and spawns it at the
        // top block. Missing it left every block in place while the golem still spawned.
        Block head = setBlock(0, 64, 0, Material.CARVED_PUMPKIN);
        Block body = setBlock(0, 65, 0, Material.IRON_BLOCK);
        Block base = setBlock(0, 66, 0, Material.IRON_BLOCK);
        Block arm1 = setBlock(1, 65, 0, Material.IRON_BLOCK);
        Block arm2 = setBlock(-1, 65, 0, Material.IRON_BLOCK);

        assertTrue(invokeDetect("detectIronGolem", spawnAt(base)));

        for (Block b : List.of(base, body, head, arm1, arm2)) {
            verify(bll).removeBlock(b);
            verify(b).setType(Material.AIR);
        }
    }

    @Test
    void testDetectIronGolemLyingDownRemovesAllBlocks() throws Exception {
        grid = new HashMap<>();
        // Golem lying flat: head-body-base along X, arms along Y.
        Block head = setBlock(2, 64, 0, Material.CARVED_PUMPKIN);
        Block body = setBlock(1, 64, 0, Material.IRON_BLOCK);
        Block base = setBlock(0, 64, 0, Material.IRON_BLOCK);
        Block arm1 = setBlock(1, 65, 0, Material.IRON_BLOCK);
        Block arm2 = setBlock(1, 63, 0, Material.IRON_BLOCK);

        assertTrue(invokeDetect("detectIronGolem", spawnAt(base)));

        for (Block b : List.of(base, body, head, arm1, arm2)) {
            verify(bll).removeBlock(b);
            verify(b).setType(Material.AIR);
        }
    }

    @Test
    void testDetectSnowmanUpsideDownRemovesAllBlocks() throws Exception {
        grid = new HashMap<>();
        Block head = setBlock(0, 64, 0, Material.CARVED_PUMPKIN);
        Block body = setBlock(0, 65, 0, Material.SNOW_BLOCK);
        Block base = setBlock(0, 66, 0, Material.SNOW_BLOCK);

        assertTrue(invokeDetect("detectSnowman", spawnAt(base)));

        for (Block b : List.of(base, body, head)) {
            verify(bll).removeBlock(b);
            verify(b).setType(Material.AIR);
        }
    }

    @Test
    void testPreSpawnDoesNotSpawnGolemWhenStructureMissing() throws Exception {
        grid = new HashMap<>();
        Block stray = setBlock(0, 65, 0, Material.IRON_BLOCK);
        Location loc = spawnAt(stray);
        when(loc.getWorld()).thenReturn(world);

        Method m = EntityLimitListener.class.getDeclaredMethod("preSpawn", EntityType.class, SpawnReason.class,
                Location.class);
        m.setAccessible(true);
        m.invoke(ell, EntityType.IRON_GOLEM, SpawnReason.BUILD_IRONGOLEM, loc);

        // No blocks were consumed, so no golem may be handed out.
        verify(world, never()).spawnEntity(any(Location.class), any(EntityType.class));
    }

    /** Coordinate-keyed mock blocks whose getRelative() walks the shared grid. */
    private Map<List<Integer>, Block> grid;

    private Block gridBlock(int x, int y, int z) {
        return grid.computeIfAbsent(List.of(x, y, z), k -> {
            Block b = mock(Block.class);
            when(b.getType()).thenReturn(Material.AIR);
            when(b.getRelative(any(BlockFace.class))).thenAnswer(inv -> {
                BlockFace f = inv.getArgument(0);
                return gridBlock(x + f.getModX(), y + f.getModY(), z + f.getModZ());
            });
            return b;
        });
    }

    private Block setBlock(int x, int y, int z, Material type) {
        Block b = gridBlock(x, y, z);
        when(b.getType()).thenReturn(type);
        return b;
    }

    private Location spawnAt(Block block) {
        Location loc = mock(Location.class);
        when(loc.getBlock()).thenReturn(block);
        return loc;
    }

    private boolean invokeDetect(String method, Location loc) throws Exception {
        Method m = EntityLimitListener.class.getDeclaredMethod(method, Location.class);
        m.setAccessible(true);
        return (boolean) m.invoke(ell, loc);
    }

    // --- Spawn-egg interact guard tests (#134) ---

    @Test
    void testSpawnEggOnEntityAtLimitIsCancelled() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ENDERMAN, 4); // seeded count is 4 -> at limit
        Player p = eggPlayer(Material.ENDERMAN_SPAWN_EGG, EquipmentSlot.HAND);
        Entity clicked = withPdc(mock(Entity.class));
        when(clicked.getLocation()).thenReturn(location);
        PlayerInteractEntityEvent e = new PlayerInteractEntityEvent(p, clicked, EquipmentSlot.HAND);

        ell.onSpawnEggUseOnEntity(e);

        // Cancelled before the egg is consumed, rather than only blocking the later spawn.
        assertTrue(e.isCancelled());
    }

    @Test
    void testSpawnEggOnEntityUnderLimitNotCancelled() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ENDERMAN, 10); // count 4 < 10
        Player p = eggPlayer(Material.ENDERMAN_SPAWN_EGG, EquipmentSlot.HAND);
        Entity clicked = withPdc(mock(Entity.class));
        when(clicked.getLocation()).thenReturn(location);
        PlayerInteractEntityEvent e = new PlayerInteractEntityEvent(p, clicked, EquipmentSlot.HAND);

        ell.onSpawnEggUseOnEntity(e);

        assertFalse(e.isCancelled());
    }

    @Test
    void testNonSpawnEggOnEntityIgnored() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ENDERMAN, 4);
        Player p = eggPlayer(Material.STICK, EquipmentSlot.HAND);
        Entity clicked = withPdc(mock(Entity.class));
        when(clicked.getLocation()).thenReturn(location);
        PlayerInteractEntityEvent e = new PlayerInteractEntityEvent(p, clicked, EquipmentSlot.HAND);

        ell.onSpawnEggUseOnEntity(e);

        assertFalse(e.isCancelled());
    }

    @Test
    void testSpawnEggOnBlockAtLimitIsCancelled() {
        ibc.setEntityLimit(Environment.NORMAL, EntityType.ENDERMAN, 4);
        Player p = mock(Player.class);
        when(p.isOp()).thenReturn(false);
        when(p.hasPermission(anyString())).thenReturn(false);
        when(p.getUniqueId()).thenReturn(UUID.randomUUID());
        Block clicked = mock(Block.class);
        when(clicked.getLocation()).thenReturn(location);
        PlayerInteractEvent e = new PlayerInteractEvent(p, Action.RIGHT_CLICK_BLOCK,
                new ItemStack(Material.ENDERMAN_SPAWN_EGG), clicked, BlockFace.UP);

        ell.onSpawnEggUseOnBlock(e);

        // PlayerInteractEvent.isCancelled() is deprecated; cancelling denies the item-in-hand use
        assertEquals(Event.Result.DENY, e.useItemInHand());
    }

    private Player eggPlayer(Material item, EquipmentSlot hand) {
        Player p = mock(Player.class);
        when(p.isOp()).thenReturn(false);
        when(p.hasPermission(anyString())).thenReturn(false);
        when(p.getUniqueId()).thenReturn(UUID.randomUUID());
        PlayerInventory inv = mock(PlayerInventory.class);
        when(p.getInventory()).thenReturn(inv);
        when(inv.getItem(hand)).thenReturn(new ItemStack(item));
        return p;
    }

}
