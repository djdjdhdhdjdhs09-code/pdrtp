package rw.pdrtp;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;

import java.time.Duration;
import java.util.Locale;

/** One teleport: closing particle ring, big title with a progress bar, boss bar, then a landing title with the biome. */
final class Anim extends BukkitRunnable {
    private final PDRTP pl;
    private final Player p;
    private final World world;
    private final ConfigurationSection cfg;
    private final boolean instant;
    private int total, t;
    private Location start;
    private volatile Location target;
    private volatile boolean failed;
    private boolean started, finished;
    private String biome = "";
    private BossBar bar;

    Anim(PDRTP pl, Player p, World world, ConfigurationSection cfg) {
        this.pl = pl;
        this.p = p;
        this.world = world;
        this.cfg = cfg;
        this.instant = p.hasPermission("pdrtp.instant");
    }

    private static Component c(String mini) {
        return PDRTP.MM.deserialize(mini);
    }

    void start() {
        start = p.getLocation().clone();
        total = instant ? 2 : Math.max(1, pl.getConfig().getInt("countdown-seconds", 3)) * 20;
        bar = BossBar.bossBar(c("<gradient:#7c5cff:#00e5ff><bold>RTP</bold></gradient> <gray>Finding a safe place..."), 0f,
                BossBar.Color.PURPLE, BossBar.Overlay.NOTCHED_10);
        if (!instant) p.showBossBar(bar);
        pl.finder().find(world, cfg.getInt("min", 500), cfg.getInt("max", 5000), cfg.getInt("center-x", 0), cfg.getInt("center-z", 0))
                .thenAccept(loc -> {
                    if (loc == null) {
                        failed = true;
                        return;
                    }
                    biome = pretty(loc);
                    target = loc;
                });
        started = true;
        runTaskTimer(pl, 0L, 2L);
    }

    private static String pretty(Location l) {
        String k = l.getBlock().getBiome().getKey().getKey().replace('_', ' ');
        return k.toUpperCase(Locale.ROOT);
    }

    /** the countdown ends quietly (player left, plugin disabled) */
    void stop() {
        if (finished) return;
        finished = true;
        if (started) {
            try {
                cancel();
            } catch (IllegalStateException ignored) {
            }
        }
        p.hideBossBar(bar);
        pl.running.remove(p.getUniqueId());
    }

    /** the teleport is cancelled with a message */
    void abort(String reasonKey) {
        if (finished) return;
        stop();
        p.clearTitle();
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.6f);
        p.showTitle(Title.title(c("<red><bold>CANCELLED"), c("<gray>" + pl.msg(reasonKey)),
                Title.Times.times(Duration.ZERO, Duration.ofMillis(1500), Duration.ofMillis(500))));
    }

    @Override
    public void run() {
        if (finished) return;
        if (!p.isOnline()) {
            stop();
            return;
        }
        t += 2;
        if (!instant && pl.getConfig().getBoolean("cancel-on-move", true)) {
            Location now = p.getLocation();
            if (now.getWorld() != start.getWorld() || Math.hypot(now.getX() - start.getX(), now.getZ() - start.getZ()) > 0.6) {
                abort("moved");
                return;
            }
        }
        if (failed) {
            abort("no-spot");
            return;
        }
        if (!instant) ring();
        if (!instant && (t == 2 || t % 20 == 0) && t < total) second();
        if (!instant) bar.progress(Math.min(1f, (float) t / total));
        if (t >= total) {
            if (target != null) go();
            else if (t > total + 400) abort("no-spot");
        }
    }

    /** two particle spirals that rise and close in around the player */
    private void ring() {
        Location b = p.getLocation();
        World w = p.getWorld();
        double k = Math.min(1.0, (double) t / total);
        double radius = 1.3 - 0.8 * k, h = ((t % 30) / 30.0) * 2.2, a = t * 0.45;
        for (int i = 0; i < 2; i++) {
            double ang = a + i * Math.PI;
            w.spawnParticle(Particle.END_ROD, b.getX() + Math.cos(ang) * radius, b.getY() + h, b.getZ() + Math.sin(ang) * radius, 1, 0, 0, 0, 0);
        }
        w.spawnParticle(Particle.PORTAL, b.getX(), b.getY() + 1, b.getZ(), 6, 0.4, 0.7, 0.4, 0.4);
    }

    /** once per second: title with a progress bar, sound, boss bar text */
    private void second() {
        int left = (int) Math.ceil((total - t) / 20.0);
        int secs = total / 20;
        int done = Math.max(0, Math.min(secs, secs - left));
        String blocks = "<#00e5ff>" + "▰".repeat(done) + "<dark_gray>" + "▱".repeat(secs - done);
        p.showTitle(Title.title(c("<gradient:#7c5cff:#00e5ff><bold>TELEPORTING</bold></gradient>"),
                c(blocks + " <white>" + left + "s <dark_gray>• <gray>stand still"),
                Title.Times.times(Duration.ZERO, Duration.ofMillis(1300), Duration.ofMillis(100))));
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.6f, 0.7f + 0.8f * (float) t / total);
        bar.name(target == null
                ? c("<gradient:#7c5cff:#00e5ff><bold>RTP</bold></gradient> <gray>Finding a safe place...")
                : c("<gradient:#7c5cff:#00e5ff><bold>RTP</bold></gradient> <gray>Landing in <white>" + biome.toLowerCase(Locale.ROOT)));
    }

    private void go() {
        Location dest = target;
        stop();
        p.clearTitle();
        p.teleportAsync(dest).thenAccept(ok -> Bukkit.getScheduler().runTask(pl, () -> {
            if (ok && p.isOnline()) arrive(dest);
        }));
    }

    private void arrive(Location dest) {
        World w = dest.getWorld();
        Location mid = dest.clone().add(0, 1, 0);
        w.spawnParticle(Particle.REVERSE_PORTAL, mid, 120, 0.5, 1, 0.5, 0.6);
        w.spawnParticle(Particle.END_ROD, mid, 40, 0.4, 1, 0.4, 0.15);
        w.playSound(dest, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
        p.playSound(dest, Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.4f);
        int protect = pl.getConfig().getInt("protect-seconds", 5);
        if (protect > 0) p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, protect * 20, 4, false, false));
        double dx = dest.getX() - (start.getWorld() == w ? start.getX() : cfg.getInt("center-x", 0));
        double dz = dest.getZ() - (start.getWorld() == w ? start.getZ() : cfg.getInt("center-z", 0));
        int dist = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
        p.showTitle(Title.title(c("<gradient:#ffd36e:#ff6ec7><bold>" + biome + "</bold></gradient>"),
                c("<gray>X <white>" + dest.getBlockX() + " <gray>Z <white>" + dest.getBlockZ() + " <dark_gray>• <gray>" + dist + " blocks away"),
                Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(2800), Duration.ofMillis(900))));
        pl.setCooldown(p);
    }
                }
