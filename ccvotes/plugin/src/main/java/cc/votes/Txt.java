package cc.votes;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Texts. Only the sixteen classic colours and plain characters are used, so older and browser clients show the same thing. */
final class Txt {
    static final String PREFIX = "&8[&aVote&8] &7";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", Locale.ENGLISH);

    private Txt() { }

    /** Text with & colours, never italic (item names and lore are italic by default). */
    static Component c(String s) { return LEGACY.deserialize(s).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE); }
    static void to(CommandSender s, String text) { s.sendMessage(c(PREFIX + text)); }
    static String when(long at) { return at <= 0 ? "never" : WHEN.format(Instant.ofEpochMilli(at).atZone(Votes.ZONE)) + " PT"; }
    static String span(long ms) {
        long m = Math.max(1, (ms + 59_999) / 60_000);
        return m < 60 ? m + "m" : m < 48 * 60 ? m / 60 + "h " + m % 60 + "m" : m / 1440 + " days";
    }
    static String plural(long n, String one) { return n + " " + one + (n == 1 ? "" : "s"); }
}
