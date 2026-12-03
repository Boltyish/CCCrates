package cc.crates.bukkit;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;

/** Chat helper: purple/gold house style, no raw user text interpreted as formatting. */
public final class Msg {
    public static final String PREFIX = ChatColor.DARK_PURPLE + "" + ChatColor.BOLD + "[" + ChatColor.GOLD + ChatColor.BOLD + "Crates"
            + ChatColor.DARK_PURPLE + ChatColor.BOLD + "] " + ChatColor.GRAY;

    private Msg() {
    }

    public static void send(CommandSender to, String message) {
        if (to != null) {
            to.sendMessage(PREFIX + message);
        }
    }

    public static void ok(CommandSender to, String message) {
        send(to, ChatColor.GREEN + message);
    }

    public static void bad(CommandSender to, String message) {
        send(to, ChatColor.RED + message);
    }

    public static String gold(String s) {
        return ChatColor.GOLD + s;
    }

    public static String purple(String s) {
        return ChatColor.DARK_PURPLE + "" + ChatColor.BOLD + s;
    }

    /** Strip anything that could be abused as formatting from names that came from outside. */
    public static String plain(String s) {
        return s == null ? "" : ChatColor.stripColor(s).replaceAll("[\\p{Cntrl}]", "");
    }
}
