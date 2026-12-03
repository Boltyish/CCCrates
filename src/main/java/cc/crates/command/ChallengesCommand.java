package cc.crates.command;

import cc.crates.bukkit.Msg;
import cc.crates.gui.ChallengeController;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** /challenges (alias /challenge): opens the weekly challenge GUI for a verified player. */
public final class ChallengesCommand implements CommandExecutor {
    private final ChallengeController controller;

    public ChallengesCommand(ChallengeController controller) {
        this.controller = controller;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            Msg.bad(sender, "Players only.");
            return true;
        }
        if (!p.hasPermission("cccrates.use")) {
            Msg.bad(p, "You do not have permission.");
            return true;
        }
        controller.open(p);
        return true;
    }
}
