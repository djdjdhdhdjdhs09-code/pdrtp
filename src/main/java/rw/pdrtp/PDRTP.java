package rw.pdrtp;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class PDRTP extends JavaPlugin implements CommandExecutor, TabCompleter, Listener {
    static final MiniMessage MM = MiniMessage.miniMessage();
    final Map<UUID, Anim> running = new HashMap<>();
    private final Map<UUID, Long> cooldown = new HashMap<>();
    private final Map<UUID, Long> safeUntil = new HashMap<>();
    private Gui gui;
    private Finder finder;

    Finder finder() {
        return finder;
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        finder = new Finder(this);
        gui = new Gui(this);
        getServer().getPluginManager().registerEvents(this, this);
        getCommand("rtp").setExecutor(this);
        getCommand("rtp").setTabCompleter(this);
    }

    @Override
    public void onDisable() {
        for (Anim a : new ArrayList<>(running.values())) a.stop();
    }

    String msg(String key) {
        return getConfig().getString("messages." + key, key);
    }

    void say(Player p, String key) {
        p.sendMessage(MM.deserialize(msg("prefix") + msg(key)));
    }

    /** keys of the enabled worlds from the config */
    List<String> keys() {
        List<String> out = new ArrayList<>();
        ConfigurationSection ws = getConfig().getConfigurationSection("worlds");
        if (ws == null) return out;
        for (String k : ws.getKeys(false)) {
            if (ws.getBoolean(k + ".enabled", true)) out.add(k);
        }
        return out;
    }

    long cooldownLeft(Player p) {
        if (p.hasPermission("pdrtp.bypass")) return 0;
        Long until = cooldown.get(p.getUniqueId());
        if (until == null) return 0;
        return Math.max(0, (until - System.currentTimeMillis() + 999) / 1000);
    }

    void setCooldown(Player p) {
        int s = getConfig().getInt("cooldown-seconds", 60);
        if (s > 0) cooldown.put(p.getUniqueId(), System.currentTimeMillis() + s * 1000L);
    }

    /** play a sound from the config (sounds.<key>); a blank name = silent */
    void play(Player p, String key) {
        String name = getConfig().getString("sounds." + key + ".name", "");
        if (name == null || name.isBlank()) return;
        p.playSound(p.getLocation(), name, (float) getConfig().getDouble("sounds." + key + ".volume", 1.0),
                (float) getConfig().getDouble("sounds." + key + ".pitch", 1.0));
    }

    /** no fall damage for a few seconds after the sky drop */
    void protect(Player p) {
        int s = getConfig().getInt("protect-seconds", 5);
        if (s > 0) safeUntil.put(p.getUniqueId(), System.currentTimeMillis() + s * 1000L);
    }

    void start(Player p, String key) {
        if (!p.hasPermission("pdrtp.use")) {
            say(p, "no-permission");
            return;
        }
        ConfigurationSection s = getConfig().getConfigurationSection("worlds." + key);
        if (s == null || !s.getBoolean("enabled", true)) {
            say(p, "unknown");
            return;
        }
        World w = Bukkit.getWorld(s.getString("world", ""));
        if (w == null) {
            say(p, "no-world");
            return;
        }
        if (running.containsKey(p.getUniqueId())) {
            say(p, "busy");
            return;
        }
        long left = cooldownLeft(p);
        if (left > 0) {
            p.sendMessage(MM.deserialize(msg("prefix") + msg("cooldown").replace("<n>", String.valueOf(left))));
            return;
        }
        Anim a = new Anim(this, p, w, s);
        running.put(p.getUniqueId(), a);
        a.start();
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        Anim a = running.get(p.getUniqueId());
        if (a != null && a.dropping()) {
            e.setCancelled(true);
            return;
        }
        Long until = safeUntil.get(p.getUniqueId());
        if (until != null && until > System.currentTimeMillis() && e.getCause() == EntityDamageEvent.DamageCause.FALL) {
            e.setCancelled(true);
            return;
        }
        if (a != null && getConfig().getBoolean("cancel-on-damage", true)) a.abort("damaged");
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent e) {
        if (!e.isSneaking()) return;
        Anim a = running.get(e.getPlayer().getUniqueId());
        if (a != null) a.skip();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Anim a = running.get(e.getPlayer().getUniqueId());
        if (a != null) a.stop();
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (a.length > 0 && a[0].equalsIgnoreCase("reload")) {
            if (!s.hasPermission("pdrtp.admin")) return true;
            reloadConfig();
            s.sendMessage(MM.deserialize(msg("prefix") + msg("reloaded")));
            return true;
        }
        if (!(s instanceof Player p)) {
            s.sendMessage("Players only.");
            return true;
        }
        if (a.length == 0) {
            gui.open(p);
        } else {
            start(p, a[0].toLowerCase());
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            for (String k : keys()) if (k.startsWith(a[0].toLowerCase())) out.add(k);
        }
        return out;
    }
}
