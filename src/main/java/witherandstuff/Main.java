package witherandstuff;

import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.projectiles.ProjectileSource;

public class Main extends JavaPlugin implements Listener {
    NamespacedKey skullKey;
    private Boss boss;
    private final Map<UUID, Long> warned = new HashMap<>();

    @Override public void onEnable() {
        saveDefaultConfig();
        skullKey = new NamespacedKey(this, "skull");
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override public void onDisable() {
        if (boss != null) boss.end(true);
    }

    void bossEnded() { boss = null; }

    boolean on(String what) { return getConfig().getBoolean("activado." + what, true); }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length != 1 || !(args[0].equalsIgnoreCase("activar") || args[0].equalsIgnoreCase("desactivar"))) return false;
        boolean value = args[0].equalsIgnoreCase("activar");
        getConfig().set("activado." + cmd.getName(), value);
        saveConfig();
        sender.sendMessage(Component.text(cmd.getName() + (value ? " activado" : " desactivado"),
                value ? NamedTextColor.GREEN : NamedTextColor.RED));
        return true;
    }

    private void notYet(Player p) {
        long now = System.currentTimeMillis();
        if (now - warned.getOrDefault(p.getUniqueId(), 0L) < 3000) return;
        warned.put(p.getUniqueId(), now);
        p.sendMessage(Component.text("el mundo aun necesita tiempo..", NamedTextColor.DARK_PURPLE));
    }

    @EventHandler(ignoreCancelled = true)
    public void portal(PlayerPortalEvent e) {
        World.Environment from = e.getFrom().getWorld().getEnvironment();
        boolean nether = e.getCause() == PlayerTeleportEvent.TeleportCause.NETHER_PORTAL && from != World.Environment.NETHER;
        boolean end = e.getCause() == PlayerTeleportEvent.TeleportCause.END_PORTAL && from != World.Environment.THE_END;
        if ((nether && !on("nether")) || (end && !on("end"))) {
            e.setCancelled(true);
            notYet(e.getPlayer());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void placeSkull(BlockPlaceEvent e) {
        if (e.getBlockPlaced().getType() != Material.WITHER_SKELETON_SKULL
                && e.getBlockPlaced().getType() != Material.WITHER_SKELETON_WALL_SKULL) return;
        if (on("wither") && boss == null) return;
        for (int x = -1; x <= 1; x++) for (int y = -2; y <= 0; y++) for (int z = -1; z <= 1; z++) {
            Material m = e.getBlockPlaced().getRelative(x, y, z).getType();
            if (m == Material.SOUL_SAND || m == Material.SOUL_SOIL) {
                e.setCancelled(true);
                notYet(e.getPlayer());
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void spawn(CreatureSpawnEvent e) {
        if (!(e.getEntity() instanceof Wither w) || e.getSpawnReason() != CreatureSpawnEvent.SpawnReason.BUILD_WITHER) return;
        if (!on("wither") || boss != null) { e.setCancelled(true); return; }
        boss = new Boss(this, w);
        boss.start();
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void damage(EntityDamageEvent e) {
        Entity damager = e instanceof EntityDamageByEntityEvent by ? by.getDamager() : null;
        if (damager instanceof WitherSkull s
                && "visual".equals(s.getPersistentDataContainer().get(skullKey, org.bukkit.persistence.PersistentDataType.STRING))) {
            e.setCancelled(true);
            return;
        }
        if (boss == null || !e.getEntity().equals(boss.wither)) return;
        Player attacker = null;
        if (damager instanceof Player p) attacker = p;
        else if (damager instanceof Projectile pr) {
            ProjectileSource src = pr.getShooter();
            if (src instanceof Player p) attacker = p;
        }
        boss.hurt(e, attacker);
    }

    @EventHandler public void explode(EntityExplodeEvent e) {
        if (e.getEntity().getPersistentDataContainer().has(skullKey)) e.blockList().clear();
    }

    @EventHandler public void death(EntityDeathEvent e) {
        if (boss != null && e.getEntity().equals(boss.wither)) {
            e.getDrops().clear();
            boss.end(false);
        }
    }

    /** Entrega la estrella; si el jugador no está, se guarda para cuando vuelva. */
    void giveStar(UUID id) {
        Player p = Bukkit.getPlayer(id);
        if (p == null || p.isDead()) {
            String path = "pendientes." + id;
            getConfig().set(path, getConfig().getInt(path) + 1);
            saveConfig();
            return;
        }
        for (ItemStack left : p.getInventory().addItem(new ItemStack(Material.NETHER_STAR)).values())
            p.getWorld().dropItem(p.getLocation(), left).setOwner(id);
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
    }

    private void pending(Player p) {
        String path = "pendientes." + p.getUniqueId();
        int n = getConfig().getInt(path);
        if (n == 0) return;
        getConfig().set(path, null);
        saveConfig();
        Bukkit.getScheduler().runTaskLater(this, () -> { for (int i = 0; i < n; i++) giveStar(p.getUniqueId()); }, 40L);
    }

    @EventHandler public void join(PlayerJoinEvent e) { pending(e.getPlayer()); }
    @EventHandler public void respawn(PlayerRespawnEvent e) { pending(e.getPlayer()); }
}
