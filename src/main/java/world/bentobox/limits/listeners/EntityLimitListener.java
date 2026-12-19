package world.bentobox.limits.listeners;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import org.bukkit.*;
import org.bukkit.World.Environment;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.*;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.vehicle.VehicleCreateEvent;
import org.bukkit.inventory.ItemStack;
import org.eclipse.jdt.annotation.Nullable;
import world.bentobox.bentobox.BentoBox;
import world.bentobox.bentobox.api.localization.TextVariables;
import world.bentobox.bentobox.api.user.User;
import world.bentobox.bentobox.database.objects.Island;
import world.bentobox.limits.EntityGroup;
import world.bentobox.limits.DisplayNames;
import world.bentobox.limits.Limits;
import world.bentobox.limits.Settings;
import world.bentobox.limits.objects.IslandBlockCount;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Listener for entity limit events and logic.
 *
 * <p>Counts are stored persistently per-island per-environment in {@link IslandBlockCount}
 * (see {@code envEntityCounts}). This listener increments on successful spawn and
 * decrements on {@link EntityRemoveEvent} (excluding chunk unload), so counts remain
 * accurate even when nether/end chunks are unloaded — fixes
 * <a href="https://github.com/BentoBoxWorld/Limits/issues/43">issue #43</a>.
 */
public class EntityLimitListener implements Listener {
    /** Permission node for bypassing limits. */
    private static final String MOD_BYPASS = "mod.bypass";
    /** Locale reference for the entity limit notification. */
    private static final String ENTITY_LIMIT_HIT = "entity-limits.hit-limit";
    /** Notification placeholder for the entity name. */
    private static final String ENTITY_PLACEHOLDER = "[entity]";
    /** Locale reference for the block limit notification. */
    private static final String BLOCK_LIMIT_HIT = "block-limits.hit-limit";
    /** Notification placeholder for the block material name. */
    private static final String BLOCK_PLACEHOLDER = "[material]";
    private final Limits addon;
    /** Entity UUIDs that have just spawned to prevent double-processing. */
    private final List<UUID> justSpawned = new ArrayList<>();
    /** Maps entity UUID to island ID so decrement works even when the entity dies off-island. */
    private final Map<UUID, String> entityIslandMap = new HashMap<>();
    /**
     * Spawn reasons that come straight from something a player did, so the player always gets the
     * limit message. The {@code BUILD_*} reasons and armor stands are handled in
     * {@link #isPlayerAction}.
     */
    private static final Set<SpawnReason> PLAYER_ACTIONS = EnumSet.of(SpawnReason.MOUNT, SpawnReason.BREEDING,
            SpawnReason.SPAWNER_EGG, SpawnReason.BUCKET, SpawnReason.SHEARED, SpawnReason.DUPLICATION);
    /** Last time (ms) a player was sent an automatic-spawn limit message, keyed by player, island and limit. */
    private final Map<String, Long> lastLimitMessage = new HashMap<>();
    /** Cardinal directions used for block structure detection. */
    private static final List<BlockFace> CARDINALS = List.of(BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH,
            BlockFace.EAST, BlockFace.WEST, BlockFace.DOWN);
    /** One block face per axis, used to find golem arms regardless of orientation. */
    private static final List<BlockFace> ARM_AXES = List.of(BlockFace.NORTH, BlockFace.EAST, BlockFace.UP);

    public EntityLimitListener(Limits addon) {
        this.addon = addon;
    }

    private static Environment envOf(World w) {
        Environment env = w.getEnvironment();
        return Settings.ENVIRONMENTS.contains(env) ? env : Environment.NORMAL;
    }

    /* =========================================================================
     * Limit-check handlers (LOW priority — cancel if at limit)
     * ========================================================================= */

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onMinecart(VehicleCreateEvent vehicleCreateEvent) {
        if (!addon.inGameModeWorld(vehicleCreateEvent.getVehicle().getWorld())
                || Limits.isExempt(vehicleCreateEvent.getVehicle())) return;
        if (justSpawned.contains(vehicleCreateEvent.getVehicle().getUniqueId())) {
            justSpawned.remove(vehicleCreateEvent.getVehicle().getUniqueId());
            return;
        }
        addon.getIslands().getProtectedIslandAt(vehicleCreateEvent.getVehicle().getLocation())
                .filter(i -> !i.isSpawn())
                .ifPresent(island -> {
                    AtLimitResult res = atLimit(island, vehicleCreateEvent.getVehicle());
                    if (res.hit()) {
                        vehicleCreateEvent.setCancelled(true);
                        this.tellPlayers(island, vehicleCreateEvent.getVehicle().getLocation(),
                                vehicleCreateEvent.getVehicle(), SpawnReason.MOUNT, res);
                    }
                });
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBreed(final EntityBreedEvent entityBreedEvent) {
        if (!addon.inGameModeWorld(entityBreedEvent.getEntity().getWorld())) return;

        boolean playerBred = entityBreedEvent.getBreeder() instanceof Player;
        boolean bypass = false;
        if (entityBreedEvent.getBreeder() instanceof Player player) {
            bypass = player.isOp() || player.hasPermission(addon.getPlugin().getIWM()
                    .getPermissionPrefix(entityBreedEvent.getEntity().getWorld()) + MOD_BYPASS);
        }

        if (!bypass) {
            // Natural breeding (villagers, bees, etc.) has no player to inform — suppress the
            // hit-limit message so an auto-breeder at the limit doesn't spam nearby players.
            checkLimit(entityBreedEvent, entityBreedEvent.getEntity(), SpawnReason.BREEDING, false, playerBred);
        }

        // Cancelled breed: put both parents on a breeding cooldown so the pair doesn't retry
        // immediately. Villagers are covered — AbstractVillager extends Breedable.
        if (entityBreedEvent.isCancelled()
                && entityBreedEvent.getFather() instanceof Breedable father
                && entityBreedEvent.getMother() instanceof Breedable mother) {
            father.setBreed(false);
            mother.setBreed(false);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCreatureSpawn(final CreatureSpawnEvent creatureSpawnEvent) {
        if (!addon.inGameModeWorld(creatureSpawnEvent.getLocation().getWorld())
                || Limits.isExempt(creatureSpawnEvent.getEntity())) return;
        // Already checked and counted by an earlier spawn event for this same entity (see
        // trackSpawn). Checking it again would count it against its own limit and cancel it.
        if (entityIslandMap.containsKey(creatureSpawnEvent.getEntity().getUniqueId())) return;
        if (justSpawned.contains(creatureSpawnEvent.getEntity().getUniqueId())) {
            justSpawned.remove(creatureSpawnEvent.getEntity().getUniqueId());
            return;
        }
        // BEEHIVE: a bee leaving its hive is not a new bee — its count was decremented when it
        // entered (EntityRemoveEvent ENTER_BLOCK), and the MONITOR tracker re-increments on exit,
        // so the enter/exit cycle is net-zero. Cancelling the exit would strand the bee: the
        // server keeps it as a hive occupant and retries every few ticks, spamming the hit-limit
        // message and permanently trapping bees whenever the island is at its limit for any other
        // reason. Over-limit bees (e.g. from placing a hive item with stored bees) simply block
        // further spawns and breeding until the population drops.
        if (creatureSpawnEvent.getSpawnReason().equals(SpawnReason.SHOULDER_ENTITY)
                || creatureSpawnEvent.getSpawnReason().equals(SpawnReason.BEEHIVE)
                || (!(creatureSpawnEvent.getEntity() instanceof Villager)
                        && creatureSpawnEvent.getSpawnReason().equals(SpawnReason.BREEDING))) {
            return;
        }
        // A copper golem turns its copper block into a copper chest with no place event,
        // bypassing the COPPER_CHEST block limit (#276). Cancel the build if at that limit.
        if (isBuildCopperGolem(creatureSpawnEvent.getSpawnReason())
                && checkCopperChestLimit(creatureSpawnEvent)) {
            return;
        }
        if (creatureSpawnEvent.getSpawnReason().equals(SpawnReason.BUILD_SNOWMAN)
                || creatureSpawnEvent.getSpawnReason().equals(SpawnReason.BUILD_IRONGOLEM)) {
            checkLimit(creatureSpawnEvent, creatureSpawnEvent.getEntity(), creatureSpawnEvent.getSpawnReason(),
                    addon.getSettings().isAsyncGolums());
        } else {
            checkLimit(creatureSpawnEvent, creatureSpawnEvent.getEntity(), creatureSpawnEvent.getSpawnReason(),
                    false);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBlock(HangingPlaceEvent hangingPlaceEvent) {
        if (!addon.inGameModeWorld(hangingPlaceEvent.getBlock().getWorld())
                || Limits.isExempt(hangingPlaceEvent.getEntity())) return;
        Player player = hangingPlaceEvent.getPlayer();
        if (player == null) return;
        addon.getIslands().getIslandAt(hangingPlaceEvent.getEntity().getLocation()).ifPresent(island -> {
            boolean bypass = Objects.requireNonNull(player).isOp() || player.hasPermission(
                    addon.getPlugin().getIWM().getPermissionPrefix(hangingPlaceEvent.getEntity().getWorld())
                            + MOD_BYPASS);
            if (bypass || island.isSpawn()) {
                return;
            }
            AtLimitResult res = atLimit(island, hangingPlaceEvent.getEntity());
            if (res.hit()) {
                hangingPlaceEvent.setCancelled(true);
                if (!addon.getSettings().isShowLimitMessages()) {
                    return;
                }
                User u = User.getInstance(player);
                if (res.getTypelimit() != null) {
                    u.notify(BLOCK_LIMIT_HIT, BLOCK_PLACEHOLDER,
                            DisplayNames.entity(u, hangingPlaceEvent.getEntity().getType()),
                            TextVariables.NUMBER, String.valueOf(res.getTypelimit().getValue()));
                } else {
                    u.notify(BLOCK_LIMIT_HIT, BLOCK_PLACEHOLDER,
                            res.getGrouplimit().getKey().getName() + " ("
                                    + res.getGrouplimit().getKey().getTypes().stream()
                                            .map(x -> DisplayNames.entity(u, x))
                                            .collect(Collectors.joining(", "))
                                    + ")",
                            TextVariables.NUMBER, String.valueOf(res.getGrouplimit().getValue()));
                }
            }
        });
    }

    /**
     * Limit entities that only fire {@link EntityPlaceEvent} when placed, such as cushions (#307).
     * Armor stands, boats and minecarts fire it too, but they are limited by
     * {@link #onCreatureSpawn} and {@link #onMinecart}, so they are skipped here.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent e) {
        Entity entity = e.getEntity();
        if (Limits.isPlaceOnly(entity) && !Limits.isExempt(entity)) {
            checkPlayerLimit(e, e.getPlayer(), entity.getLocation(), entity.getType());
        }
    }

    /**
     * Deny spawn-egg use the moment a player would exceed an entity limit, before the egg is
     * consumed. The {@link CreatureSpawnEvent} path already cancels the over-limit spawn, but by
     * then the egg item has been used up; cancelling the interaction here keeps the egg (#134).
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSpawnEggUseOnBlock(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) {
            return;
        }
        EntityType type = spawnEggType(e.getItem());
        if (type != null) {
            checkPlayerLimit(e, e.getPlayer(), e.getClickedBlock().getLocation(), type);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSpawnEggUseOnEntity(PlayerInteractEntityEvent e) {
        // PlayerInteractEntityEvent.getHand() is never null (always HAND or OFF_HAND)
        EntityType type = spawnEggType(e.getPlayer().getInventory().getItem(e.getHand()));
        if (type != null) {
            checkPlayerLimit(e, e.getPlayer(), e.getRightClicked().getLocation(), type);
        }
    }

    /**
     * Cancel an event that would create an entity of {@code type} at {@code location} if the
     * island is at that entity's limit, telling the player. A null player (e.g. a placement with
     * no player) gets no bypass and no message.
     */
    private void checkPlayerLimit(Cancellable event, @Nullable Player player, Location location, EntityType type) {
        if (!addon.inGameModeWorld(location.getWorld())) {
            return;
        }
        addon.getIslands().getIslandAt(location).ifPresent(island -> {
            boolean bypass = player != null && (player.isOp() || player.hasPermission(
                    addon.getPlugin().getIWM().getPermissionPrefix(location.getWorld()) + MOD_BYPASS));
            if (bypass || island.isSpawn()) {
                return;
            }
            AtLimitResult res = atLimit(island, type, envOf(location.getWorld()));
            if (res.hit()) {
                event.setCancelled(true);
                if (player != null) {
                    notifyEntityLimit(player, type, res);
                }
            }
        });
    }

    /**
     * Resolve the entity type a spawn-egg item would create, e.g. {@code PIG_SPAWN_EGG -> PIG}.
     *
     * @return the entity type, or {@code null} if the item is not a recognised spawn egg
     */
    private EntityType spawnEggType(ItemStack item) {
        if (item == null) {
            return null;
        }
        String name = item.getType().name();
        if (!name.endsWith("_SPAWN_EGG")) {
            return null;
        }
        try {
            return EntityType.valueOf(name.substring(0, name.length() - "_SPAWN_EGG".length()));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private void notifyEntityLimit(Player player, EntityType type, AtLimitResult res) {
        if (!addon.getSettings().isShowLimitMessages()) {
            return;
        }
        User u = User.getInstance(player);
        if (res.getTypelimit() != null) {
            u.notify(ENTITY_LIMIT_HIT, ENTITY_PLACEHOLDER,
                    DisplayNames.entity(u, type), TextVariables.NUMBER,
                    String.valueOf(res.getTypelimit().getValue()));
        } else {
            u.notify(ENTITY_LIMIT_HIT, ENTITY_PLACEHOLDER,
                    res.getGrouplimit().getKey().getName() + " ("
                            + res.getGrouplimit().getKey().getTypes().stream()
                                    .map(x -> DisplayNames.entity(u, x))
                                    .collect(Collectors.joining(", "))
                            + ")",
                    TextVariables.NUMBER, String.valueOf(res.getGrouplimit().getValue()));
        }
    }

    /* =========================================================================
     * Increment handlers (MONITOR priority — count entities that actually spawned)
     * ========================================================================= */

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreatureSpawnTrack(final CreatureSpawnEvent e) {
        trackSpawn(e.getEntity());
        // The copper block became a copper chest as part of the (uncancelled) build; count it
        // so the COPPER_CHEST limit is enforceable and the count stays accurate (#276).
        if (isBuildCopperGolem(e.getSpawnReason())) {
            Material chest = addon.getBlockLimitListener().getCopperChestMaterial();
            if (chest != null) {
                addon.getBlockLimitListener().addBlockCount(e.getLocation(), chest.getKey());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleCreateTrack(final VehicleCreateEvent e) {
        trackSpawn(e.getVehicle());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHangingPlaceTrack(final HangingPlaceEvent e) {
        trackSpawn(e.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityPlaceTrack(final EntityPlaceEvent e) {
        // Other placed entities are counted by their spawn or vehicle event
        if (Limits.isPlaceOnly(e.getEntity())) {
            trackSpawn(e.getEntity());
        }
    }

    private void trackSpawn(Entity entity) {
        if (entity == null || Limits.isExempt(entity)) return;
        // One entity can raise more than one spawn event. UpgradeableSpawners fires its own
        // CreatureSpawnEvent for a stack's replacement mob, then adds the mob to the world, which
        // fires the real one. Counting both left the count one higher for every kill from a stack.
        // An entity already in the map has been counted and not removed since.
        if (entityIslandMap.containsKey(entity.getUniqueId())) return;
        World w = entity.getWorld();
        if (!addon.inGameModeWorld(w)) return;
        addon.getIslands().getIslandAt(entity.getLocation())
                .filter(island -> !island.isSpawn())
                .ifPresent(island -> {
                    addon.getBlockLimitListener().incrementEntity(island, envOf(w), entity.getType());
                    entityIslandMap.put(entity.getUniqueId(), island.getUniqueId());
                });
    }

    /**
     * Populate {@link #entityIslandMap} for entities loaded from chunks on
     * server start or chunk reload. Freshly spawned entities go through
     * {@link #trackSpawn} and are already in the map, so we skip them to
     * avoid an unnecessary {@code getIslandAt} lookup.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityAddToWorld(EntityAddToWorldEvent e) {
        Entity entity = e.getEntity();
        if (!Limits.isTracked(entity) || Limits.isExempt(entity)) return;

        UUID uuid = entity.getUniqueId();
        if (entityIslandMap.containsKey(uuid)) return;

        World w = entity.getWorld();
        if (!addon.inGameModeWorld(w)) return;

        addon.getIslands().getIslandAt(entity.getLocation())
                .filter(island -> !island.isSpawn())
                .ifPresent(island -> entityIslandMap.put(uuid, island.getUniqueId()));
    }

    /* =========================================================================
     * Decrement on permanent removal
     * ========================================================================= */

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityRemove(EntityRemoveEvent e) {
        Entity entity = e.getEntity();
        // Entities unloaded with their chunk are still alive — don't decrement. Drop the cached
        // island mapping so it can't leak for entities that never load again; onEntityAddToWorld
        // re-populates it on chunk reload.
        if (e.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
            entityIslandMap.remove(entity.getUniqueId());
            return;
        }
        // An entity whose spawn was cancelled (e.g. by onCreatureSpawn at the limit) is discarded
        // without ever entering the world, and without this event. But if the spawning plugin then
        // calls remove() on the discarded object, Paper fires this event anyway — it does so before
        // checking whether the entity was already removed. That entity was never counted, so
        // decrementing for it would drift the count below the real population and let the next
        // spawn through the limit. isInWorld() is false for such an entity and true for one that is
        // dying or being removed normally.
        if (!entity.isInWorld()) {
            entityIslandMap.remove(entity.getUniqueId());
            return;
        }
        // A living entity that died was already decremented by onEntityDeath. Its health is 0 from
        // the death until this removal, which comes when the death animation ends. One removed
        // without dying, such as a slime eaten by a frog, still has health and is decremented here.
        if (entity instanceof LivingEntity living && living.isDead()) {
            entityIslandMap.remove(entity.getUniqueId());
            return;
        }
        decrement(entity);
    }

    /**
     * Decrement the moment a living entity dies, not when its body is removed. Plugins that
     * clear the body themselves, such as mob stackers that replace a killed stack member with a
     * fresh entity, often remove it in a way that fires no {@link EntityRemoveEvent}, and so do
     * armor stands broken by a player. Waiting for the removal would leave the dead entity counted
     * for good, while the replacement is counted as a new spawn. A cancelled death leaves the
     * entity alive, so it is ignored.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDeath(EntityDeathEvent e) {
        LivingEntity entity = e.getEntity();
        if (Limits.isTracked(entity)) {
            decrement(entity);
        }
    }

    private void decrement(Entity entity) {
        World w = entity.getWorld();
        // Exempt entities were never counted, so there is nothing to decrement
        if (!addon.inGameModeWorld(w) || Limits.isExempt(entity)) return;

        String islandId = entityIslandMap.remove(entity.getUniqueId());
        if (islandId != null) {
            addon.getBlockLimitListener().decrementEntity(islandId, envOf(w), entity.getType());
            return;
        }

        addon.getIslands().getIslandAt(entity.getLocation())
                .filter(island -> !island.isSpawn())
                .ifPresent(island -> addon.getBlockLimitListener().decrementEntity(island.getUniqueId(), envOf(w),
                        entity.getType()));
    }

    /* =========================================================================
     * Portal: move count between envs on same island
     * ========================================================================= */

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityPortal(EntityPortalEvent e) {
        if (e.getTo() == null || e.getTo().getWorld() == null) return;
        Entity entity = e.getEntity();
        if (Limits.isExempt(entity)) return;
        World fromWorld = entity.getWorld();
        World toWorld = e.getTo().getWorld();
        Environment fromEnv = envOf(fromWorld);
        Environment toEnv = envOf(toWorld);
        if (fromEnv == toEnv) return;
        if (!addon.inGameModeWorld(fromWorld) && !addon.inGameModeWorld(toWorld)) return;

        // No EntityRemoveEvent guard is needed here: Paper suppresses the event for
        // dimension changes (RemovalReason.CHANGED_DIMENSION carries a null Bukkit cause),
        // so the source-world removal never reaches onEntityRemove.

        // Decrement at source if on a tracked island. Prefer the cached island mapping (where the
        // entity was actually counted) over the current location — the entity may have wandered
        // off its island or be standing in a portal outside the protection range, in which case
        // getIslandAt would miss and the count would drift.
        if (addon.inGameModeWorld(fromWorld)) {
            String islandId = entityIslandMap.remove(entity.getUniqueId());
            if (islandId != null) {
                addon.getBlockLimitListener().decrementEntity(islandId, fromEnv, entity.getType());
            } else {
                addon.getIslands().getIslandAt(entity.getLocation())
                        .filter(island -> !island.isSpawn())
                        .ifPresent(island -> addon.getBlockLimitListener().decrementEntity(island.getUniqueId(),
                                fromEnv, entity.getType()));
            }
        }
        // Increment at destination if on a tracked island
        if (addon.inGameModeWorld(toWorld)) {
            addon.getIslands().getIslandAt(e.getTo())
                    .filter(island -> !island.isSpawn())
                    .ifPresent(island -> {
                        addon.getBlockLimitListener().incrementEntity(island, toEnv, entity.getType());
                        entityIslandMap.put(entity.getUniqueId(), island.getUniqueId());
                    });
        }
    }

    /* =========================================================================
     * Limit-checking core
     * ========================================================================= */

    /**
     * Whether the spawn reason is a copper golem build. Matched by name so the addon links
     * and runs on servers older than 1.21.9, where {@code BUILD_COPPERGOLEM} is absent.
     */
    private static boolean isBuildCopperGolem(SpawnReason reason) {
        return reason.name().equals("BUILD_COPPERGOLEM");
    }

    /**
     * When a copper golem is built its copper block is replaced by a copper chest without a
     * {@link org.bukkit.event.block.BlockPlaceEvent}, so the {@code COPPER_CHEST} block limit
     * is never checked. Cancel the build if the island is already at that limit (#276).
     *
     * @return true if the spawn was cancelled because the copper chest limit was hit
     */
    private boolean checkCopperChestLimit(CreatureSpawnEvent e) {
        Material chest = addon.getBlockLimitListener().getCopperChestMaterial();
        if (chest == null) {
            return false;
        }
        Location loc = e.getLocation();
        int limit = addon.getBlockLimitListener().checkBlockLimit(loc, chest.getKey());
        if (limit < 0) {
            return false;
        }
        e.setCancelled(true);
        tellPlayersBlockLimit(loc, chest, limit);
        return true;
    }

    /**
     * Notify players near {@code location} that a block limit was hit, mirroring the block
     * listener's own {@code block-limits.hit-limit} message.
     */
    private void tellPlayersBlockLimit(Location location, Material material, int limit) {
        if (!addon.getSettings().isShowLimitMessages()) {
            return;
        }
        World w = location.getWorld();
        if (w == null) {
            return;
        }
        Bukkit.getScheduler().runTask(addon.getPlugin(), () -> {
            for (Entity ent : w.getNearbyEntities(location, 5, 5, 5)) {
                if (ent instanceof Player p) {
                    p.updateInventory();
                    User u = User.getInstance(p);
                    u.notify(BLOCK_LIMIT_HIT, BLOCK_PLACEHOLDER,
                            DisplayNames.material(u, material.getKey()),
                            TextVariables.NUMBER, String.valueOf(limit));
                }
            }
        });
    }

    private boolean checkLimit(Cancellable cancelableEvent, LivingEntity livingEntity, SpawnReason spawnReason,
            boolean runAsync) {
        return checkLimit(cancelableEvent, livingEntity, spawnReason, runAsync, true);
    }

    private boolean checkLimit(Cancellable cancelableEvent, LivingEntity livingEntity, SpawnReason spawnReason,
            boolean runAsync, boolean notify) {
        Location l = livingEntity.getLocation();
        if (runAsync) {
            cancelableEvent.setCancelled(true);
        }
        return processIsland(cancelableEvent, livingEntity, l, spawnReason, runAsync, notify);
    }

    private boolean processIsland(Cancellable cancelableEvent, LivingEntity livingEntity, Location location,
            SpawnReason spawnReason, boolean runAsync, boolean notify) {
        Optional<Island> optionalIsland = addon.getIslands().getIslandAt(livingEntity.getLocation());
        if (optionalIsland.isEmpty()) {
            if (runAsync) {
                cancelableEvent.setCancelled(false);
            }
            return true;
        }
        Island island = optionalIsland.get();
        AtLimitResult res = atLimit(island, livingEntity);
        if (island.isSpawn() || !res.hit()) {
            if (runAsync) {
                Bukkit.getScheduler().runTask(BentoBox.getInstance(),
                        () -> preSpawn(livingEntity.getType(), spawnReason, location));
            }
        } else {
            if (runAsync) {
                livingEntity.remove();
            } else {
                cancelableEvent.setCancelled(true);
            }
            if (notify) {
                tellPlayers(island, location, livingEntity, spawnReason, res);
            }
            return false;
        }
        return true;
    }

    private void preSpawn(EntityType entityType, SpawnReason spawnReason, Location location) {
        boolean built = switch (spawnReason) {
            case BUILD_IRONGOLEM -> detectIronGolem(location);
            case BUILD_SNOWMAN -> detectSnowman(location);
            case BUILD_WITHER -> {
                detectWither(location);
                yield true;
            }
            default -> throw new IllegalArgumentException("Unexpected value: " + spawnReason);
        };
        if (!built) {
            // The structure could not be found and erased, so spawning now would hand out a
            // free mob while the blocks stay in place (a duplication exploit).
            return;
        }
        Entity entity = location.getWorld().spawnEntity(location, entityType);
        justSpawned.add(entity.getUniqueId());
        if (spawnReason == SpawnReason.BUILD_WITHER) {
            location.getWorld().createExplosion(location, 7F, true, true, entity);
        }
    }

    /**
     * Find and erase a freshly built iron golem. Vanilla accepts the pattern in any orientation
     * (upright, upside down or lying on its side), so the structure is searched along every axis.
     *
     * @return {@code true} if the structure was found and erased
     */
    private boolean detectIronGolem(Location location) {
        for (GolemSpine spine : findGolemSpines(location, Material.IRON_BLOCK)) {
            for (BlockFace bf : ARM_AXES) {
                if (bf == spine.up() || bf == spine.up().getOppositeFace()) {
                    continue; // arms are perpendicular to the head-body-base column
                }
                Block arm1 = spine.body().getRelative(bf);
                Block arm2 = spine.body().getRelative(bf.getOppositeFace());
                if (arm1.getType() == Material.IRON_BLOCK && arm2.getType() == Material.IRON_BLOCK) {
                    eraseBlocks(spine.head(), spine.body(), spine.base(), arm1, arm2);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Find and erase a freshly built snow golem, in any orientation.
     *
     * @return {@code true} if the structure was found and erased
     */
    private boolean detectSnowman(Location location) {
        List<GolemSpine> spines = findGolemSpines(location, Material.SNOW_BLOCK);
        if (spines.isEmpty()) {
            return false;
        }
        GolemSpine spine = spines.getFirst();
        eraseBlocks(spine.head(), spine.body(), spine.base());
        return true;
    }

    /**
     * Locate the head-body-base column of a freshly built golem or snowman.
     *
     * <p>The {@link CreatureSpawnEvent} location for a built mob is not guaranteed to be a
     * particular block of the structure, and vanilla matches the pattern in every orientation.
     * So, for every direction, look up to two blocks from the spawn block for a carved pumpkin
     * whose next two blocks (going back towards the spawn) are the body material.
     *
     * @return every matching column; empty if there is none
     */
    private List<GolemSpine> findGolemSpines(Location location, Material bodyMaterial) {
        List<GolemSpine> result = new ArrayList<>();
        Block spawn = location.getBlock();
        for (BlockFace up : CARDINALS) {
            BlockFace down = up.getOppositeFace();
            Block head = spawn;
            for (int i = 0; i < 3; i++) {
                if (isGolemHead(head)) {
                    Block body = head.getRelative(down);
                    Block base = body.getRelative(down);
                    if (body.getType() == bodyMaterial && base.getType() == bodyMaterial) {
                        result.add(new GolemSpine(head, body, base, up));
                    }
                }
                head = head.getRelative(up);
            }
        }
        return result;
    }

    /** A golem's head, body and base, and the direction from the body towards the head. */
    private record GolemSpine(Block head, Block body, Block base, BlockFace up) {
    }

    private boolean isGolemHead(Block block) {
        return block.getType() == Material.CARVED_PUMPKIN || block.getType() == Material.JACK_O_LANTERN;
    }

    private void eraseBlocks(Block... blocks) {
        for (Block b : blocks) {
            addon.getBlockLimitListener().removeBlock(b);
            b.setType(Material.AIR);
        }
    }

    private void detectWither(Location location) {
        Block legs = location.getBlock();
        addon.getBlockLimitListener().removeBlock(legs);
        legs.setType(Material.AIR);
        for (BlockFace bf : CARDINALS) {
            Block body = legs.getRelative(bf);
            if (isWither(body)) {
                Block head = body.getRelative(bf);
                if (isWitherHead(head) && eraseWitherIfArmsMatch(body, head, bf)) {
                    return;
                }
            }
        }
    }

    private boolean isWitherHead(Block block) {
        return block.getType().equals(Material.WITHER_SKELETON_SKULL)
                || block.getType().equals(Material.WITHER_SKELETON_WALL_SKULL);
    }

    private boolean eraseWitherIfArmsMatch(Block body, Block head, BlockFace bf) {
        for (BlockFace bf2 : CARDINALS) {
            Block arm1 = body.getRelative(bf2);
            Block arm2 = body.getRelative(bf2.getOppositeFace());
            Block head2 = arm1.getRelative(bf);
            Block head3 = arm2.getRelative(bf);
            if (isWither(arm1) && isWither(arm2)
                    && arm1.getRelative(bf.getOppositeFace()).isEmpty()
                    && arm2.getRelative(bf.getOppositeFace()).isEmpty()
                    && isWitherHead(head2) && isWitherHead(head3)) {
                addon.getBlockLimitListener().removeBlock(body);
                addon.getBlockLimitListener().removeBlock(arm1);
                addon.getBlockLimitListener().removeBlock(arm2);
                addon.getBlockLimitListener().removeBlock(head);
                addon.getBlockLimitListener().removeBlock(head2);
                addon.getBlockLimitListener().removeBlock(head3);
                body.setType(Material.AIR);
                arm1.setType(Material.AIR);
                arm2.setType(Material.AIR);
                head.setType(Material.AIR);
                head2.setType(Material.AIR);
                head3.setType(Material.AIR);
                return true;
            }
        }
        return false;
    }

    private boolean isWither(Block block) {
        return Tag.WITHER_SUMMON_BASE_BLOCKS.isTagged(block.getType());
    }

    /**
     * Whether a spawn is the direct result of a player's action, as opposed to an automatic cause
     * such as a raid, trial spawner or dispenser. Armor stands are placed with a generic spawn
     * reason, so they are matched by type.
     */
    private static boolean isPlayerAction(EntityType type, SpawnReason reason) {
        return type == EntityType.ARMOR_STAND || PLAYER_ACTIONS.contains(reason)
                || reason.name().startsWith("BUILD_");
    }

    /**
     * Rate-limits the messages players get because an automatic spawn near them hit a limit, so a
     * raid, trial spawner or dispenser running at the limit doesn't flood their chat. Must run on
     * the main thread.
     *
     * @param player - player who would get the message
     * @param limitKey - identifies the island and the limit that was hit
     * @return true if the message may be sent now (and records it), false if still cooling down
     */
    private boolean cooldownPassed(Player player, String limitKey) {
        long cooldownMs = addon.getSettings().getLimitMessageCooldown() * 1000L;
        if (cooldownMs <= 0) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (lastLimitMessage.size() > 1000) {
            lastLimitMessage.values().removeIf(t -> now - t >= cooldownMs);
        }
        String key = player.getUniqueId() + "|" + limitKey;
        Long last = lastLimitMessage.get(key);
        if (last != null && now - last < cooldownMs) {
            return false;
        }
        lastLimitMessage.put(key, now);
        return true;
    }

    private void tellPlayers(Island island, Location location, Entity entity, SpawnReason spawnReason,
            AtLimitResult res) {
        if (!addon.getSettings().isShowLimitMessages()) {
            return;
        }
        if (spawnReason.equals(SpawnReason.SPAWNER) || spawnReason.equals(SpawnReason.NATURAL)
                || spawnReason.equals(SpawnReason.INFECTION) || spawnReason.equals(SpawnReason.NETHER_PORTAL)
                || spawnReason.equals(SpawnReason.REINFORCEMENTS) || spawnReason.equals(SpawnReason.SLIME_SPLIT)) {
            return;
        }
        World w = location.getWorld();
        if (w == null) return;
        boolean playerAction = isPlayerAction(entity.getType(), spawnReason);
        String limitKey = island.getUniqueId() + "|"
                + (res.getTypelimit() != null ? "entity:" + res.getTypelimit().getKey().name()
                        : "group:" + res.getGrouplimit().getKey().getName());
        Bukkit.getScheduler().runTask(addon.getPlugin(), () -> {
            for (Entity ent : w.getNearbyEntities(location, 5, 5, 5)) {
                if (ent instanceof Player p) {
                    p.updateInventory();
                    if (!playerAction && !cooldownPassed(p, limitKey)) {
                        continue;
                    }
                    User u = User.getInstance(p);
                    if (res.getTypelimit() != null) {
                        u.notify(ENTITY_LIMIT_HIT, ENTITY_PLACEHOLDER,
                                DisplayNames.entity(u, entity.getType()),
                                TextVariables.NUMBER, String.valueOf(res.getTypelimit().getValue()));
                    } else {
                        u.notify(ENTITY_LIMIT_HIT, ENTITY_PLACEHOLDER,
                                res.getGrouplimit().getKey().getName() + " ("
                                        + res.getGrouplimit().getKey().getTypes().stream()
                                                .map(x -> DisplayNames.entity(u, x))
                                                .collect(Collectors.joining(", "))
                                        + ")",
                                TextVariables.NUMBER, String.valueOf(res.getGrouplimit().getValue()));
                    }
                }
            }
        });
    }

    /**
     * Check whether a new entity of the given type would put the island over its limit
     * for the entity's current environment.
     */
    AtLimitResult atLimit(Island island, Entity entity) {
        return atLimit(island, entity.getType(), envOf(entity.getWorld()));
    }

    AtLimitResult atLimit(Island island, EntityType type, Environment env) {
        @Nullable
        IslandBlockCount ibc = addon.getBlockLimitListener().getIsland(island.getUniqueId());
        // Shared dimension limits: the overworld's limits apply to the island's count across all dimensions
        boolean shared = addon.getSettings().isSharedDimensionLimits();
        Environment limitEnv = Settings.limitEnv(env, shared);

        int limitAmount = resolveTypeLimit(ibc, limitEnv, type);
        Map<EntityGroup, Integer> groupsLimits = resolveGroupLimits(ibc, limitEnv, type);

        if (limitAmount < 0 && groupsLimits.isEmpty()) {
            return new AtLimitResult();
        }

        AtLimitResult typeResult = checkTypeLimit(ibc, env, type, limitAmount, shared);
        if (typeResult.hit()) return typeResult;

        return checkGroupLimits(ibc, env, groupsLimits, shared);
    }

    private int resolveTypeLimit(@Nullable IslandBlockCount ibc, Environment env, EntityType type) {
        int limit = ibc == null ? -1 : ibc.getEntityLimit(env, type);
        if (limit < 0) {
            Integer cfg = addon.getSettings().getLimits(env).get(type);
            if (cfg != null) limit = cfg;
        }
        return limit;
    }

    private Map<EntityGroup, Integer> resolveGroupLimits(@Nullable IslandBlockCount ibc, Environment env,
            EntityType type) {
        Map<EntityGroup, Integer> groupsLimits = new HashMap<>();
        List<EntityGroup> groupdefs = addon.getSettings().getGroupLimits().getOrDefault(type, Collections.emptyList());
        Map<String, Integer> envGroupCfg = addon.getSettings().getGroupLimits(env);
        Map<String, Integer> islandGroupOverrides = ibc == null ? Collections.emptyMap()
                : ibc.getEntityGroupLimits(env);
        for (EntityGroup def : groupdefs) {
            int limit = islandGroupOverrides.getOrDefault(def.getName(), envGroupCfg.getOrDefault(def.getName(), -1));
            if (limit >= 0) {
                groupsLimits.put(def, limit);
            }
        }
        return groupsLimits;
    }

    private AtLimitResult checkTypeLimit(@Nullable IslandBlockCount ibc, Environment env, EntityType type,
            int limitAmount, boolean shared) {
        if (limitAmount < 0) return new AtLimitResult();
        int count = ibc == null ? 0 : ibc.getEntityCount(env, type, shared);
        int max = limitAmount + (ibc == null ? 0 : ibc.getEntityLimitOffset(Settings.limitEnv(env, shared), type));
        return count >= max ? new AtLimitResult(type, max) : new AtLimitResult();
    }

    private AtLimitResult checkGroupLimits(@Nullable IslandBlockCount ibc, Environment env,
            Map<EntityGroup, Integer> groupsLimits, boolean shared) {
        for (Map.Entry<EntityGroup, Integer> group : groupsLimits.entrySet()) {
            if (group.getValue() < 0) continue;
            int count = sumGroupCount(ibc, env, group.getKey(), shared);
            int max = group.getValue() + (ibc == null ? 0
                    : ibc.getEntityGroupLimitOffset(Settings.limitEnv(env, shared), group.getKey().getName()));
            if (count >= max) {
                return new AtLimitResult(group.getKey(), max);
            }
        }
        return new AtLimitResult();
    }

    private int sumGroupCount(@Nullable IslandBlockCount ibc, Environment env, EntityGroup group, boolean shared) {
        if (ibc == null) return 0;
        int total = 0;
        for (EntityType t : group.getTypes()) {
            total += ibc.getEntityCount(env, t, shared);
        }
        return total;
    }

    static class AtLimitResult {
        private Map.Entry<EntityType, Integer> typelimit;
        private Map.Entry<EntityGroup, Integer> grouplimit;

        public AtLimitResult() {
        }

        public AtLimitResult(EntityType type, int limit) {
            typelimit = new AbstractMap.SimpleEntry<>(type, limit);
        }

        public AtLimitResult(EntityGroup type, int limit) {
            grouplimit = new AbstractMap.SimpleEntry<>(type, limit);
        }

        public boolean hit() {
            return typelimit != null || grouplimit != null;
        }

        public Map.Entry<EntityType, Integer> getTypelimit() {
            return typelimit;
        }

        public Map.Entry<EntityGroup, Integer> getGrouplimit() {
            return grouplimit;
        }
    }
}
