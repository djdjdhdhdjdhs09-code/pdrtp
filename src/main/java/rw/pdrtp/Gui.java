package rw.pdrtp;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/** The /rtp menu: a Dialog screen (not a chest) with one button per place. */
final class Gui {
    private static final ClickCallback.Options ONCE = ClickCallback.Options.builder().uses(1).build();
    private static final String TITLE = "<gradient:#7c5cff:#00e5ff><bold>PD RTP</bold></gradient>";
    private final PDRTP pl;

    Gui(PDRTP pl) {
        this.pl = pl;
    }

    private static Component c(String mini) {
        return PDRTP.MM.deserialize(mini);
    }

    void open(Player p) {
        List<ActionButton> acts = new ArrayList<>();
        for (String key : pl.keys()) {
            ConfigurationSection s = pl.getConfig().getConfigurationSection("worlds." + key);
            World w = s == null ? null : Bukkit.getWorld(s.getString("world", ""));
            if (w == null) continue;
            String color = s.getString("color", "#7cc7ff");
            Component label = c("<" + color + ">" + s.getString("icon", "✦") + " <bold>" + s.getString("name", key) + "</bold>");
            Component tip = c("<gray>Distance: <white>" + s.getInt("min", 500) + " - " + s.getInt("max", 5000) + " blocks<newline><gray>Players there: <white>" + w.getPlayers().size());
            acts.add(ActionButton.create(label, tip, 200,
                    DialogAction.customClick((view, audience) -> Bukkit.getScheduler().runTask(pl, () -> pl.start(p, key)), ONCE)));
        }
        if (acts.isEmpty()) {
            pl.say(p, "no-world");
            return;
        }
        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.plainMessage(c("<gray>Pick where to go. You will land on a safe random spot.")));
        long left = pl.cooldownLeft(p);
        if (left > 0) body.add(DialogBody.plainMessage(c("<red>Cooldown: <white>" + left + "s")));
        ActionButton close = ActionButton.create(c("<gray>Close"), null, 200, null);
        p.showDialog(Dialog.create(f -> f.empty()
                .base(DialogBase.builder(c(TITLE)).canCloseWithEscape(true).body(body).build())
                .type(DialogType.multiAction(acts, close, 1))));
    }
}
