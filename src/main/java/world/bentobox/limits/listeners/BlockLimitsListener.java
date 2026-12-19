package world.bentobox.limits.listeners;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.World.Environment;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.TechnicalPiston;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.entity.EntityType;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.Nullable;

import com.google.common.base.Enums;

import world.bentobox.bentobox.api.events.island.IslandDeleteEvent;
import world.bentobox.bentobox.api.localization.TextVariables;
import world.bentobox.bentobox.api.user.User;
import world.bentobox.bentobox.database.Database;
import world.bentobox.bentobox.database.objects.Island;
import world.bentobox.bentobox.util.Util;
import world.bentobox.limits.DisplayNames;
import world.bentobox.limits.Limits;
import world.bentobox.limits.Settings;
import world.bentobox.limits.objects.IslandBlockCount;

/**
 * @author tastybento
 */
public class BlockLimitsListener implements Listener {

    /** Blocks that are not counted */
    private static final List<NamespacedKey> DO_NOT_COUNT = List.of(Material.LAVA.getKey(), Material.WATER.getKey(),
            Material.AIR.getKey(), Material.FIRE.getKey(), Material.END_PORTAL.getKey(),
            Material.NETHER_PORTAL.getKey());
    /** Plants that grow as a vertical column on top of themselves. */
    public static final List<NamespacedKey> STACKABLE = List.of(Material.SUGAR_CANE.getKey(),
            Material.BAMBOO.getKey(), Material.KELP.getKey());

    /*
     * Materials added in Minecraft 1.21.9 ("Copper Age"). Resolved by name so the
     * addon links and runs on older servers (< 1.21.9) where these constants are
     * absent, instead of throwing NoSuchFieldError. Absent Optional == not on this server.
     */
    @Nullable
    private static final Material COPPER_WALL_TORCH = Enums.getIfPresent(Material.class, "COPPER_WALL_TORCH").orNull();
    @Nullable
    private static final Material COPPER_TORCH = Enums.getIfPresent(Material.class, "COPPER_TORCH").orNull();
    @Nullable
    private static final Material COPPER_CHEST = Enums.getIfPresent(Material.class, "COPPER_CHEST").orNull();
    /** All weathered/waxed copper chest variants that normalise to {@link #COPPER_CHEST}. */
    private static final List<Material> COPPER_CHEST_VARIANTS = List.of("EXPOSED_COPPER_CHEST", "WEATHERED_COPPER_CHEST",
            "OXIDIZED_COPPER_CHEST", "WAXED_COPPER_CHEST", "WAXED_EXPOSED_COPPER_CHEST", "WAXED_WEATHERED_COPPER_CHEST",
            "WAXED_OXIDIZED_COPPER_CHEST").stream().map(name -> Enums.getIfPresent(Material.class, name).orNull())
            .filter(Objects::nonNull).toList();

    /**
     * Variant block materials mapped to the canonical material we count them as.
     * Pistons are handled separately because the canonical form depends on block data.
     */
    private static final Map<Material, Material> VARIANT_MAP = new EnumMap<>(Material.class);
    static {
        VARIANT_MAP.put(Material.CHIPPED_ANVIL, Material.ANVIL);
        VARIANT_MAP.put(Material.DAMAGED_ANVIL, Material.ANVIL);
        VARIANT_MAP.put(Material.REDSTONE_WALL_TORCH, Material.REDSTONE_TORCH);
        VARIANT_MAP.put(Material.WALL_TORCH, Material.TORCH);
        VARIANT_MAP.put(Material.ZOMBIE_WALL_HEAD, Material.ZOMBIE_HEAD);
        VARIANT_MAP.put(Material.CREEPER_WALL_HEAD, Material.CREEPER_HEAD);
        VARIANT_MAP.put(Material.PLAYER_WALL_HEAD, Material.PLAYER_HEAD);
        VARIANT_MAP.put(Material.DRAGON_WALL_HEAD, Material.DRAGON_HEAD);
        VARIANT_MAP.put(Material.BAMBOO_SAPLING, Material.BAMBOO);
        // A kelp column is KELP_PLANT segments topped by KELP; growth converts the old
        // KELP tip to KELP_PLANT with no Bukkit event, so both must count as one material (#294)
        VARIANT_MAP.put(Material.KELP_PLANT, Material.KELP);
        // 1.21.9 materials: only mapped when present on this server
        if (COPPER_WALL_TORCH != null && COPPER_TORCH != null) {
            VARIANT_MAP.put(COPPER_WALL_TORCH, COPPER_TORCH);
        }
        if (COPPER_CHEST != null) {
            COPPER_CHEST_VARIANTS.forEach(variant -> VARIANT_MAP.put(variant, COPPER_CHEST));
        }
    }

    /** Save every 10 blocks of change */
    private static final Integer CHANGE_LIMIT = 9;
    private final Limits addon;
    private final Map<String, IslandBlockCount> islandCountMap = new HashMap<>();
    private final Map<String, Integer> saveMap = new HashMap<>();
    private final Database<IslandBlockCount> handler;
    private final Map<World, Map<NamespacedKey, Integer>> worldLimitMap = new HashMap<>();
    /**
     * Per-environment default limits. The "blocklimits" section seeds every env;
     * "blocklimits-nether" / "blocklimits-end" sections override one env each.
     */
    private final Map<Environment, Map<NamespacedKey, Integer>> envDefaultLimitMap = new EnumMap<>(Environment.class);

    public BlockLimitsListener(Limits addon) {
        this.addon = addon;
        for (Environment env : Settings.ENVIRONMENTS) {
            envDefaultLimitMap.put(env, new HashMap<>());
        }
        handler = new Database<>(addon, IslandBlockCount.class);
        List<String> toBeDeleted = new ArrayList<>();
        handler.loadObjects().forEach(ibc -> {
            if (addon.isCoveredGameMode(ibc.getGameMode())) {
                // Strip uncountable types from every env's count map
                ibc.getAllBlockCounts().values().forEach(m -> m.keySet().removeIf(DO_NOT_COUNT::contains));
                islandCountMap.put(ibc.getUniqueId(), ibc);
            } else {
                toBeDeleted.add(ibc.getUniqueId());
            }
        });
        toBeDeleted.forEach(handler::deleteID);
        loadAllLimits();
    }

    /**
     * Loads the default and world-specific limits
     */
    private void loadAllLimits() {
        // Pass 1: "blocklimits" applies to every env as the global default
        if (addon.getConfig().isConfigurationSection("blocklimits")) {
            ConfigurationSection limitConfig = addon.getConfig().getConfigurationSection("blocklimits");
            Map<NamespacedKey, Integer> base = loadLimits(Objects.requireNonNull(limitConfig));
            for (Environment env : Settings.ENVIRONMENTS) {
                envDefaultLimitMap.get(env).putAll(base);
            }
            addon.log("Loading default block limits");
        }
        // Pass 2: env-specific sections override the base for that env
        loadEnvSection("blocklimits-nether", Environment.NETHER);
        loadEnvSection("blocklimits-end", Environment.THE_END);

        // Per-world named overrides
        if (addon.getConfig().isConfigurationSection("worlds")) {
            ConfigurationSection worlds = addon.getConfig().getConfigurationSection("worlds");
            for (String worldName : Objects.requireNonNull(worlds).getKeys(false)) {
                World world = Bukkit.getWorld(worldName);
                if (world != null && addon.inGameModeWorld(world)) {
                    if (addon.getSettings().isSharedDimensionLimits()
                            && world.getEnvironment() != Environment.NORMAL) {
                        addon.logWarning("shared-dimension-limits is on, so the overworld limits apply to each"
                                + " island as a whole and the worlds: entry for " + worldName + " is ignored");
                    }
                    addon.log("Loading limits for " + world.getName());
                    ConfigurationSection matsConfig = worlds.getConfigurationSection(worldName);
                    worldLimitMap.put(world, loadLimits(Objects.requireNonNull(matsConfig)));
                }
            }
        }
    }

    private void loadEnvSection(String section, Environment env) {
        if (!addon.getConfig().isConfigurationSection(section)) return;
        ConfigurationSection cs = addon.getConfig().getConfigurationSection(section);
        addon.log("Loading " + env + " block limit overrides from " + section);
        envDefaultLimitMap.get(env).putAll(loadLimits(Objects.requireNonNull(cs)));
    }

    /**
     * Loads limit map from configuration section
     */
    private Map<NamespacedKey, Integer> loadLimits(ConfigurationSection cs) {
        Map<NamespacedKey, Integer> limits = new HashMap<>();
        for (String key : cs.getKeys(false)) {
            NamespacedKey nsKey = parseConfigKey(key);
            if (nsKey != null) {
                registerLimit(limits, nsKey, key, cs.getInt(key));
            }
        }
        return limits;
    }

    /** Parse a config key into a NamespacedKey, or null if it is an invalid namespaced key. */
    private NamespacedKey parseConfigKey(String key) {
        if (key.contains(":")) {
            NamespacedKey nsKey = NamespacedKey.fromString(key.toLowerCase(Locale.ROOT));
            if (nsKey == null) {
                Bukkit.getLogger().warning(() -> "Invalid namespaced key in config, skipping: " + key);
            }
            return nsKey;
        }
        return new NamespacedKey(NamespacedKey.MINECRAFT, key.toLowerCase(Locale.ROOT));
    }

    /** Resolve a key to a material or block tag and store its limit, warning on any mismatch. */
    private void registerLimit(Map<NamespacedKey, Integer> limits, NamespacedKey nsKey, String key, int limit) {
        if (!NamespacedKey.MINECRAFT.equals(nsKey.getNamespace())) {
            // Custom-namespace key, e.g. an ItemsAdder block id ("iafestivities:christmas/tree")
            // or an Oraxen id written as "oraxen:<itemid>". Enforced by the custom block
            // listeners when the owning plugin is installed.
            limits.put(nsKey, limit);
            return;
        }
        Material mat = Registry.MATERIAL.get(nsKey);
        if (mat != null) {
            if (!mat.isBlock()) {
                Bukkit.getLogger().warning(() -> "Non-block material in block limits config: " + key);
            } else if (DO_NOT_COUNT.contains(mat.getKey())) {
                Bukkit.getLogger().warning(() -> "Uncountable material in block limits config: " + key);
            } else {
                // Store under the canonical key so variant names (KELP_PLANT, CHIPPED_ANVIL, ...)
                // configure the same limit that block counting resolves to
                limits.put(canonicalKey(mat), limit);
            }
            return;
        }
        Tag<Material> tag = Bukkit.getTag("blocks", nsKey, Material.class);
        if (tag != null) {
            limits.put(tag.getKey(), limit);
            return;
        }
        Bukkit.getLogger().warning(() -> "Unknown material or tag in config: " + key);
    }

    /** Save the count database completely */
    public void save() {
        islandCountMap.values().stream().filter(IslandBlockCount::isChanged).forEach(handler::saveObjectAsync);
    }

    /** Resolve the env, normalising any non-standard values to NORMAL. */
    private Environment envOf(World w) {
        Environment env = w.getEnvironment();
        return Settings.ENVIRONMENTS.contains(env) ? env : Environment.NORMAL;
    }

    // Player-related events
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(BlockPlaceEvent e) {
        // BlockMultiPlaceEvent is a subclass of BlockPlaceEvent and shares its HandlerList,
        // so it is delivered here too. Let the dedicated handler count it once (see #86).
        if (e instanceof BlockMultiPlaceEvent) {
            return;
        }
        notify(e, User.getInstance(e.getPlayer()), process(e.getBlock(), true), e.getBlock().getType());
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(BlockBreakEvent e) {
        if (e.getBlock().hasMetadata("blockbreakevent-ignore")) {
            return;
        }
        handleBreak(e.getBlock());
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onTurtleEggBreak(PlayerInteractEvent e) {
        if (e.getAction().equals(Action.PHYSICAL) && e.getClickedBlock() != null
                && e.getClickedBlock().getType().equals(Material.TURTLE_EGG)) {
            handleBreak(e.getClickedBlock());
        }
    }

    private void handleBreak(Block b) {
        if (!addon.inGameModeWorld(b.getWorld())) {
            return;
        }
        // When stacked plants count as one, only the base segment was ever counted,
        // so the stems above must not be decremented here.
        NamespacedKey plantKey = canonicalKey(b.getType());
        if (!addon.getSettings().isStackedPlantsCountAsOne() && STACKABLE.contains(plantKey)) {
            Block block = b;
            while (isSamePlant(block.getRelative(BlockFace.UP).getType(), plantKey)
                    && block.getY() < b.getWorld().getMaxHeight()) {
                block = block.getRelative(BlockFace.UP);
                process(block, false);
            }
        }
        process(b, false);
        if (b.getRelative(BlockFace.UP).getType() == Material.REDSTONE_WIRE
                || b.getRelative(BlockFace.UP).getType() == Material.REPEATER
                || b.getRelative(BlockFace.UP).getType() == Material.COMPARATOR
                || b.getRelative(BlockFace.UP).getType() == Material.REDSTONE_TORCH) {
            process(b.getRelative(BlockFace.UP), false);
        }
        if (b.getRelative(BlockFace.EAST).getType() == Material.REDSTONE_WALL_TORCH) {
            process(b.getRelative(BlockFace.EAST), false);
        }
        if (b.getRelative(BlockFace.WEST).getType() == Material.REDSTONE_WALL_TORCH) {
            process(b.getRelative(BlockFace.WEST), false);
        }
        if (b.getRelative(BlockFace.SOUTH).getType() == Material.REDSTONE_WALL_TORCH) {
            process(b.getRelative(BlockFace.SOUTH), false);
        }
        if (b.getRelative(BlockFace.NORTH).getType() == Material.REDSTONE_WALL_TORCH) {
            process(b.getRelative(BlockFace.NORTH), false);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(BlockMultiPlaceEvent e) {
        notify(e, User.getInstance(e.getPlayer()), process(e.getBlock(), true), e.getBlock().getType());
    }

    private void notify(Cancellable e, User user, int limit, Material m) {
        if (limit > -1) {
            if (addon.getSettings().isShowLimitMessages()) {
                user.notify("block-limits.hit-limit",
                        "[material]", DisplayNames.material(user, m.getKey()),
                        TextVariables.NUMBER, String.valueOf(limit));
            }
            e.setCancelled(true);
        }
    }

    // Non-player events
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(BlockBurnEvent e) {
        process(e.getBlock(), false);
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(BlockExplodeEvent e) {
        processExplosion(e.blockList());
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(BlockFadeEvent e) {
        process(e.getBlock(), false);
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(BlockFormEvent e) {
        if (e instanceof EntityBlockFormEvent || e instanceof BlockSpreadEvent) {
            return;
        }
        process(e.getBlock(), false);
        if (process(e.getBlock(), e.getNewState().getBlockData(), true) > -1) {
            e.setCancelled(true);
            process(e.getBlock(), true);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(BlockSpreadEvent e) {
        process(e.getBlock(), false);
        if (process(e.getBlock(), e.getNewState().getBlockData(), true) > -1) {
            e.setCancelled(true);
            process(e.getBlock(), true);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(EntityBlockFormEvent e) {
        process(e.getBlock(), false);
        if (process(e.getBlock(), e.getNewState().getBlockData(), true) > -1) {
            e.setCancelled(true);
            process(e.getBlock(), true);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(BlockGrowEvent e) {
        if (process(e.getNewState().getBlock(), true) > -1) {
            e.setCancelled(true);
            e.getBlock().getWorld().getBlockAt(e.getBlock().getLocation()).setBlockData(e.getBlock().getBlockData());
        } else {
            process(e.getBlock(), false);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(LeavesDecayEvent e) {
        process(e.getBlock(), false);
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(EntityExplodeEvent e) {
        processExplosion(e.blockList());
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(EntityChangeBlockEvent e) {
        if (e.getTo() != Material.AIR) {
            int limit = process(e.getBlock(), e.getBlockData(), true);
            if (limit > -1) {
                e.setCancelled(true);
                return;
            }
        }
        process(e.getBlock(), false);
        if (!e.isCancelled() && e.getBlock().getType().equals(Material.FARMLAND)) {
            process(e.getBlock().getRelative(BlockFace.UP), false);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlock(BlockFromToEvent e) {
        if (e.getBlock().isLiquid()
                && (e.getToBlock().getType() == Material.REDSTONE_WIRE
                        || e.getToBlock().getType() == Material.REPEATER
                        || e.getToBlock().getType() == Material.COMPARATOR
                        || e.getToBlock().getType() == Material.REDSTONE_TORCH
                        || e.getToBlock().getType() == Material.REDSTONE_WALL_TORCH)) {
            process(e.getToBlock(), false);
        }
    }

    /** True if the given material normalises to the same stackable plant key. */
    private static boolean isSamePlant(Material below, NamespacedKey plantKey) {
        return VARIANT_MAP.getOrDefault(below, below).getKey().equals(plantKey);
    }

    /**
     * @return the canonical key for a material after variant normalisation
     */
    public static NamespacedKey canonicalKey(Material m) {
        return VARIANT_MAP.getOrDefault(m, m).getKey();
    }

    /**
     * @return true if the material is the head of an extended piston or a piston mid-move.
     * These normalise to the base piston's material in {@link #fixMaterial(BlockData)} but never
     * represent a piston of their own: the base block always exists alongside them.
     */
    public static boolean isPistonPart(Material m) {
        return m == Material.PISTON_HEAD || m == Material.MOVING_PISTON;
    }

    /**
     * Decrement every exploded block, counting an extended piston only once when both its
     * base and head are in the list. A head listed without its base still decrements, because
     * vanilla destroys the base along with the head without firing another event.
     */
    private void processExplosion(List<Block> blocks) {
        Set<Block> exploded = new HashSet<>(blocks);
        for (Block b : blocks) {
            if (!isPistonPartOfExplodedBase(b, exploded)) {
                process(b, false);
            }
        }
    }

    /**
     * True for an exploded piston part that must not be decremented itself, because its base is.
     */
    private static boolean isPistonPartOfExplodedBase(Block b, Set<Block> exploded) {
        BlockData data = b.getBlockData();
        if (data.getMaterial() == Material.MOVING_PISTON) {
            // Either a piston head in transit (its base decrements) or a pushed block
            return true;
        }
        return data.getMaterial() == Material.PISTON_HEAD
                && exploded.contains(b.getRelative(((TechnicalPiston) data).getFacing().getOppositeFace()));
    }

    /**
     * Map variant materials to their canonical form.
     */
    public NamespacedKey fixMaterial(BlockData b) {
        Material mat = b.getMaterial();
        if (mat == Material.PISTON_HEAD || mat == Material.MOVING_PISTON) {
            TechnicalPiston tp = (TechnicalPiston) b;
            return (tp.getType() == TechnicalPiston.Type.NORMAL ? Material.PISTON : Material.STICKY_PISTON).getKey();
        }
        return VARIANT_MAP.getOrDefault(mat, mat).getKey();
    }

    private int process(Block b, boolean add) {
        return process(b, b.getBlockData(), add);
    }

    /**
     * Check if a block can be placed or needs to be removed based on limits.
     *
     * @return limit amount if over limit, or -1 if no limitation
     */
    private int process(Block b, BlockData blockData, boolean add) {
        if (DO_NOT_COUNT.contains(fixMaterial(blockData))) {
            return -1;
        }
        // Stacked-plants-as-one: a segment sitting on the same plant is not counted,
        // limited, or decremented — only the base segment represents the plant.
        if (addon.getSettings().isStackedPlantsCountAsOne() && STACKABLE.contains(fixMaterial(blockData))
                && isSamePlant(b.getRelative(BlockFace.DOWN).getType(), fixMaterial(blockData))) {
            return -1;
        }
        return processKey(b.getWorld(), b.getLocation(), fixMaterial(blockData), add);
    }

    /**
     * True when the config ignores the island's center block and {@code loc} is that
     * block. Compares block coordinates so entity locations (fractional coordinates,
     * yaw/pitch) are matched correctly.
     */
    private boolean isIgnoredCenterBlock(Island island, Location loc) {
        if (!addon.getConfig().getBoolean("ignore-center-block", true)) {
            return false;
        }
        Location center = island.getCenter();
        return Objects.equals(center.getWorld(), loc.getWorld())
                && center.getBlockX() == loc.getBlockX()
                && center.getBlockY() == loc.getBlockY()
                && center.getBlockZ() == loc.getBlockZ();
    }

    /**
     * Count and limit-check a namespaced key at a location. Public so custom-block
     * listeners (ItemsAdder, Oraxen) can run their block ids through the same
     * counting and limit machinery as vanilla blocks.
     *
     * @return limit amount if at/over the limit (nothing was counted), or -1 on success
     */
    public int processKey(World world, Location location, NamespacedKey key, boolean add) {
        if (!addon.inGameModeWorld(world)) {
            return -1;
        }
        Environment env = envOf(world);
        return addon.getIslands().getIslandAt(location).map(i -> {
            String id = i.getUniqueId();
            String gameMode = addon.getGameModeName(world);
            if (gameMode.isEmpty()) {
                return -1;
            }
            if (isIgnoredCenterBlock(i, location)) {
                return -1;
            }
            islandCountMap.putIfAbsent(id, new IslandBlockCount(id, gameMode));
            if (add) {
                int limit = checkLimit(world, env, key, id);
                if (limit > -1) {
                    return limit;
                }
                islandCountMap.get(id).add(env, key);
            } else {
                islandCountMap.get(id).remove(env, key);
            }
            updateSaveMap(id);
            return -1;
        }).orElse(-1);
    }

    /**
     * Remove a block from any island limit count
     */
    public void removeBlock(Block b) {
        addon.getIslands().getIslandAt(b.getLocation()).ifPresent(i -> {
            String id = i.getUniqueId();
            String gameMode = addon.getGameModeName(b.getWorld());
            if (gameMode.isEmpty()) return;
            Environment env = envOf(b.getWorld());
            islandCountMap.computeIfAbsent(id, k -> new IslandBlockCount(id, gameMode))
                    .remove(env, fixMaterial(b.getBlockData()));
            updateSaveMap(id);
        });
    }

    private void updateSaveMap(String id) {
        if (saveMap.merge(id, 1, Integer::sum) > CHANGE_LIMIT) {
            handler.saveObjectAsync(islandCountMap.get(id));
            saveMap.remove(id);
        }
    }

    /**
     * The canonical copper chest material, or {@code null} on servers older than 1.21.9
     * where copper chests (and copper golems) do not exist.
     */
    @Nullable
    public Material getCopperChestMaterial() {
        return COPPER_CHEST;
    }

    /**
     * Read-only check of whether counting one more block of {@code key} on the island at
     * {@code loc} would exceed the active limit. Used for blocks that appear without a
     * place event — e.g. the copper chest a copper golem creates from a copper block, which
     * fires no {@link BlockPlaceEvent} and so escapes the normal check (see
     * <a href="https://github.com/BentoBoxWorld/Limits/issues/276">issue #276</a>).
     *
     * @return the limit value if already at/over it, otherwise -1
     */
    public int checkBlockLimit(Location loc, NamespacedKey key) {
        World w = loc.getWorld();
        if (w == null || !addon.inGameModeWorld(w)) {
            return -1;
        }
        Environment env = envOf(w);
        return addon.getIslands().getIslandAt(loc).map(i -> {
            String id = i.getUniqueId();
            String gameMode = addon.getGameModeName(w);
            if (gameMode.isEmpty() || isIgnoredCenterBlock(i, loc)) {
                return -1;
            }
            islandCountMap.putIfAbsent(id, new IslandBlockCount(id, gameMode));
            return checkLimit(w, env, key, id);
        }).orElse(-1);
    }

    /**
     * Unconditionally count one block of {@code key} against the island at {@code loc}.
     * Mirror of {@link #removeBlock(Block)} for blocks that are created without a place
     * event; the block really exists, so not counting it would let the count drift below
     * reality (see <a href="https://github.com/BentoBoxWorld/Limits/issues/276">issue #276</a>).
     */
    public void addBlockCount(Location loc, NamespacedKey key) {
        World w = loc.getWorld();
        if (w == null || !addon.inGameModeWorld(w)) {
            return;
        }
        addon.getIslands().getIslandAt(loc).ifPresent(i -> {
            String id = i.getUniqueId();
            String gameMode = addon.getGameModeName(w);
            if (gameMode.isEmpty() || isIgnoredCenterBlock(i, loc)) {
                return;
            }
            Environment env = envOf(w);
            islandCountMap.computeIfAbsent(id, k -> new IslandBlockCount(id, gameMode)).add(env, key);
            updateSaveMap(id);
        });
    }

    /**
     * Resolve the active limit for this material in this world for this island.
     * Priority: island-env limit, world-named limit, env-default, none.
     * When limits are shared across dimensions, the overworld's limit is compared with
     * the island's count across all dimensions.
     *
     * @return limit if at or over, or -1 if no limit
     */
    private int checkLimit(World w, Environment env, NamespacedKey m, String id) {
        boolean shared = addon.getSettings().isSharedDimensionLimits();
        int single = checkSingleLimit(w, env, m, id, shared);
        if (single > -1) {
            return single;
        }
        return checkBlockGroupLimit(env, m, islandCountMap.get(id), shared);
    }

    /**
     * Check the block groups this material belongs to: the counts of all group members
     * are summed and compared against the group's limit for this environment.
     *
     * @return group limit if at or over, or -1 if no group limit is hit
     */
    private int checkBlockGroupLimit(Environment env, NamespacedKey m, IslandBlockCount ibc, boolean shared) {
        for (world.bentobox.limits.BlockGroup group : addon.getSettings().getBlockGroups(m)) {
            int limit = addon.getSettings().getBlockGroupLimit(Settings.limitEnv(env, shared), group.getName());
            if (limit < 0) {
                continue;
            }
            int sum = group.getKeys().stream().mapToInt(k -> ibc.getBlockCount(env, k, shared)).sum();
            if (sum >= limit) {
                return limit;
            }
        }
        return -1;
    }

    private int checkSingleLimit(World w, Environment env, NamespacedKey m, String id, boolean shared) {
        IslandBlockCount ibc = islandCountMap.get(id);
        Environment limitEnv = Settings.limitEnv(env, shared);
        int limit = resolveBlockLimit(shared ? overWorld(w) : w, limitEnv, m, ibc);
        if (limit < 0) {
            return -1;
        }
        int max = limit + ibc.getBlockLimitOffset(limitEnv, m);
        return ibc.getBlockCount(env, m, shared) >= max ? max : -1;
    }

    /**
     * @return the limit for {@code m} without offsets, or -1 if it is not limited
     */
    private int resolveBlockLimit(World w, Environment env, NamespacedKey m, IslandBlockCount ibc) {
        if (ibc.isBlockLimited(env, m)) {
            return ibc.getBlockLimit(env, m);
        }
        Map<NamespacedKey, Integer> worldMap = worldLimitMap.get(w);
        if (worldMap != null && worldMap.containsKey(m)) {
            return worldMap.get(m);
        }
        Map<NamespacedKey, Integer> envDefaults = envDefaultLimitMap.get(env);
        if (envDefaults != null && envDefaults.containsKey(m)) {
            return envDefaults.get(m);
        }
        return -1;
    }

    /**
     * @return the overworld of {@code w}'s game mode, or {@code w} if it can't be found
     */
    private static World overWorld(World w) {
        return Objects.requireNonNullElse(Util.getWorld(w), w);
    }

    /**
     * Aggregate map of the resolved limits for this island in the given world. When limits are
     * shared across dimensions, every world of the game mode resolves to the overworld's limits.
     */
    public Map<NamespacedKey, Integer> getMaterialLimits(World w, String id) {
        boolean shared = addon.getSettings().isSharedDimensionLimits();
        if (shared) {
            w = overWorld(w);
        }
        Environment env = Settings.limitEnv(envOf(w), shared);
        Map<NamespacedKey, Integer> result = new HashMap<>();
        Map<NamespacedKey, Integer> envDefaults = envDefaultLimitMap.get(env);
        if (envDefaults != null) {
            result.putAll(envDefaults);
        }
        Map<NamespacedKey, Integer> worldMap = worldLimitMap.get(w);
        if (worldMap != null) {
            result.putAll(worldMap);
        }
        IslandBlockCount ibc = islandCountMap.get(id);
        if (ibc != null) {
            result.putAll(ibc.getBlockLimits(env));
            ibc.getBlockLimitsOffset(env).forEach(
                    (material, offset) -> result.put(material, result.getOrDefault(material, 0) + offset));
        }
        return result;
    }

    /**
     * Per-environment map of the env-default limits, used for tests and external introspection.
     */
    public Map<Environment, Map<NamespacedKey, Integer>> getEnvDefaultLimitMap() {
        return envDefaultLimitMap;
    }

    public Map<World, Map<NamespacedKey, Integer>> getWorldLimitMap() {
        return worldLimitMap;
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onIslandDelete(IslandDeleteEvent e) {
        islandCountMap.remove(e.getIsland().getUniqueId());
        saveMap.remove(e.getIsland().getUniqueId());
        if (handler.objectExists(e.getIsland().getUniqueId())) {
            handler.deleteID(e.getIsland().getUniqueId());
        }
    }

    public void setIsland(String islandId, IslandBlockCount ibc) {
        islandCountMap.put(islandId, ibc);
        handler.saveObjectAsync(ibc);
    }

    @Nullable
    public IslandBlockCount getIsland(String islandId) {
        return islandCountMap.get(islandId);
    }

    @NonNull
    public IslandBlockCount getIsland(Island island) {
        return islandCountMap.computeIfAbsent(island.getUniqueId(),
                k -> new IslandBlockCount(k, island.getGameMode()));
    }

    /**
     * Increment the island's entity count for this environment and batch the change
     * for a save. Creates the island's count record if it does not exist yet.
     * Entity mutations must go through this or {@link #decrementEntity} so they join
     * the batch-save cycle — block changes go through {@link #process} which handles
     * this internally.
     */
    public void incrementEntity(Island island, Environment env, EntityType type) {
        getIsland(island).incrementEntity(env, type);
        updateSaveMap(island.getUniqueId());
    }

    /**
     * Decrement the island's entity count for this environment and batch the change
     * for a save. No-op if the island has no count record.
     */
    public void decrementEntity(String islandId, Environment env, EntityType type) {
        IslandBlockCount ibc = getIsland(islandId);
        if (ibc != null) {
            ibc.decrementEntity(env, type);
            updateSaveMap(islandId);
        }
    }
}
