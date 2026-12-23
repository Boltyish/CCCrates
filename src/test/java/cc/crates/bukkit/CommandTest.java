package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockbukkit.mockbukkit.entity.PlayerMock;
import cc.crates.api.RewardRealm;
import cc.crates.command.CratesCommand;
import cc.crates.gui.GuiHolder;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Claim;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CommandTest {
    private BukkitKit k;
    private CratesCommand cmd;
    private org.bukkit.block.Block target;
    private PlacementStore store;
    private final Command dummy = new Command("crates") {
        @Override
        public boolean execute(CommandSender s, String l, String[] a) {
            return true;
        }
    };

    @BeforeEach
    void up() throws Exception {
        k = new BukkitKit(y -> y.set("caps.allow-admin-override", false));
        store = new PlacementStore(k.kit.db, () -> k.kit.clock.millis());
        cmd = new CratesCommand(k.plugin, k.controller, k.producers, store, () -> k.kit.settings,
                () -> List.of("reloaded"), () -> List.of("status ok"), p -> target);
    }

    @AfterEach
    void down() {
        k.close();
    }

    private void run(CommandSender s, String line) {
        cmd.onCommand(s, dummy, "crates", line.isEmpty() ? new String[0] : line.split(" "));
    }

    private List<String> messages(PlayerMock p) {
        List<String> out = new ArrayList<>();
        String m;
        while ((m = p.nextMessage()) != null) {
            out.add(org.bukkit.ChatColor.stripColor(m));
        }
        return out;
    }

    private PlayerMock admin(String name) {
        PlayerMock p = k.player(name, k.survival);
        p.addAttachment(k.plugin, "cccrates.admin", true);
        return p;
    }

    @Test
    void adminCommandsRequireThePermission() {
        PlayerMock p = k.player("Plain", k.survival);
        run(p, "admin givekey Plain common 1");
        assertTrue(messages(p).stream().anyMatch(m -> m.contains("permission")));
        assertEquals(0, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "common").join());
    }

    @Test
    void adminStatusAndRealmReportsWork() {
        PlayerMock owner = admin("Owner");
        run(owner, "admin status");
        run(owner, "admin realm");
        List<String> msgs = messages(owner);
        assertTrue(msgs.contains("status ok") || msgs.stream().anyMatch(m -> m.contains("status ok")));
        assertTrue(msgs.stream().anyMatch(m -> m.contains("world_nether") && m.contains(k.nether.getUID().toString())),
                "realm discovery lists loaded worlds with their uuid for config");
    }

    @Test
    void nonPlayersCannotRunPlayerCommands() {
        CommandSender s = new org.bukkit.command.ConsoleCommandSender() {
            @Override public void sendMessage(String m) { }
            @Override public void sendMessage(String[] m) { }
            @Override public void sendMessage(java.util.UUID id, String m) { }
            @Override public void sendMessage(java.util.UUID id, String[] m) { }
            @Override public org.bukkit.Server getServer() { return k.server; }
            @Override public String getName() { return "stub"; }
            @Override public net.kyori.adventure.text.Component name() { return net.kyori.adventure.text.Component.text("stub"); }
            @Override public org.bukkit.command.CommandSender.Spigot spigot() { return null; }
            @Override public boolean isConversing() { return false; }
            @Override public void acceptConversationInput(String input) { }
            @Override public boolean beginConversation(org.bukkit.conversations.Conversation c) { return false; }
            @Override public void abandonConversation(org.bukkit.conversations.Conversation c) { }
            @Override public void abandonConversation(org.bukkit.conversations.Conversation c, org.bukkit.conversations.ConversationAbandonedEvent e) { }
            @Override public void sendRawMessage(String m) { }
            @Override public void sendRawMessage(java.util.UUID id, String m) { }
            @Override public boolean isPermissionSet(String n) { return false; }
            @Override public boolean isPermissionSet(org.bukkit.permissions.Permission p) { return false; }
            @Override public boolean hasPermission(String n) { return false; }
            @Override public boolean hasPermission(org.bukkit.permissions.Permission p) { return false; }
            @Override public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin pl, String n, boolean v) { return null; }
            @Override public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin pl) { return null; }
            @Override public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin pl, String n, boolean v, int t) { return null; }
            @Override public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin pl, int t) { return null; }
            @Override public void removeAttachment(org.bukkit.permissions.PermissionAttachment a) { }
            @Override public void recalculatePermissions() { }
            @Override public java.util.Set<org.bukkit.permissions.PermissionAttachmentInfo> getEffectivePermissions() { return java.util.Set.of(); }
            @Override public boolean isOp() { return false; }
            @Override public void setOp(boolean v) { }
        };
        run(s, "");
        run(s, "keys");
        run(s, "admin status");
        assertEquals(0, store.all().size());
    }

    @Test
    void playerMenuAndKeysCommandsWork() {
        PlayerMock p = k.player("Alex", k.survival);
        k.service().grantKeysForTest(p.getUniqueId(), "common", 2);
        run(p, "");
        k.tick(2);
        assertTrue(p.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder);
        p.closeInventory();
        run(p, "keys");
        k.tick(2);
        assertTrue(messages(p).stream().anyMatch(m -> m.contains("Common") && m.contains("x2")));
    }

    @Test
    void givekeyResolvesVerifiedUsernamesOnlyAndRespectsCaps() {
        PlayerMock owner = admin("Owner");
        PlayerMock target = k.player("Target", k.survival);
        // unknown until a verified session was recorded
        run(owner, "admin givekey Target miner 1");
        k.tick(2);
        assertTrue(messages(owner).stream().anyMatch(m -> m.contains("Unknown or ambiguous")));
        // raw UUIDs are not accepted as identifiers
        run(owner, "admin givekey " + target.getUniqueId() + " miner 1");
        k.tick(2);
        assertEquals(0, k.service().balance(target.getUniqueId(), RewardRealm.SURVIVAL, "miner").join());

        k.service().touchAccount(target.getUniqueId(), "Target").join();
        // key source disabled by default: admin grants are refused too (nothing is mintable until enabled)
        run(owner, "admin givekey Target miner 1");
        k.tick(2);
        assertEquals(0, k.service().balance(target.getUniqueId(), RewardRealm.SURVIVAL, "miner").join());
        assertTrue(messages(owner).stream().anyMatch(m -> m.contains("Unavailable")));
    }

    @Test
    void givekeyMintsOnlyWhenTheOwnerEnabledTheSourceAndCapsHold() {
        k.reconfigure(Kit_enable("miner"));
        PlayerMock owner = admin("Owner");
        PlayerMock target = k.player("Target", k.survival);
        k.service().touchAccount(target.getUniqueId(), "Target").join();
        for (int i = 0; i < 4; i++) {
            run(owner, "admin givekey Target miner 1");
        }
        k.tick(2);
        // miner is a weekly-capped crate (see catalog): never more than its cap, override is disabled
        int bal = k.service().balance(target.getUniqueId(), RewardRealm.SURVIVAL, "miner").join();
        assertTrue(bal >= 1 && bal <= 2, "granted within the catalog cap: " + bal);
        run(owner, "admin givekey Target miner 1 override");
        k.tick(2);
        assertEquals(bal, k.service().balance(target.getUniqueId(), RewardRealm.SURVIVAL, "miner").join(),
                "override refused while caps.allow-admin-override is false");
        assertTrue(messages(owner).stream().anyMatch(m -> m.contains("Denied") || m.contains("Cap reached")));
    }

    private static java.util.function.Consumer<org.bukkit.configuration.file.YamlConfiguration> Kit_enable(String... ids) {
        return cc.crates.Kit.enableSource(ids);
    }

    @Test
    void takekeyDoesNotFreeCapUsage() {
        k.reconfigure(Kit_enable("miner"));
        PlayerMock owner = admin("Owner");
        PlayerMock target = k.player("Target", k.survival);
        k.service().touchAccount(target.getUniqueId(), "Target").join();
        run(owner, "admin givekey Target miner 1");
        k.tick(2);
        int bal = k.service().balance(target.getUniqueId(), RewardRealm.SURVIVAL, "miner").join();
        assertEquals(1, bal);
        run(owner, "admin takekey Target miner 1");
        k.tick(2);
        assertEquals(0, k.service().balance(target.getUniqueId(), RewardRealm.SURVIVAL, "miner").join());
        // audit trail exists
        List<String> audit = k.service().recentAudit(target.getUniqueId(), 10).join();
        assertTrue(audit.stream().anyMatch(a -> a.contains("KEY_TAKE")), audit.toString());
    }

    @Test
    void uncertainClaimsAreListedAndResolvedOnlyByTheOwner() {
        PlayerMock owner = admin("Owner");
        PlayerMock p = k.player("Alex", k.survival);
        k.service().grantKeysForTest(p.getUniqueId(), "common", 1);
        Scope scope = new Scope(p.getUniqueId(), RewardRealm.SURVIVAL);
        var opened = k.service().open(scope, "common", false).join();
        Claim c = opened.claim();
        assertTrue(k.service().transition(scope, c.id(), Claim.State.PENDING, Claim.State.DELIVERING, "t").join());
        assertEquals(1, k.service().recoverOnStartup().join());
        run(owner, "admin uncertain");
        k.tick(2);
        assertTrue(messages(owner).stream().anyMatch(m -> m.contains(c.id())));
        // a normal player cannot resolve
        run(p, "admin uncertain resolve " + c.id() + " delivered");
        assertEquals(1, k.service().uncertainClaims().join().size());
        // owner voids it: never auto-redelivered
        run(owner, "admin uncertain resolve " + c.id() + " void");
        k.tick(2);
        assertEquals(0, k.service().uncertainClaims().join().size());
        assertEquals(0, k.service().claims(scope, Claim.State.PENDING).join().size());
    }

    @Test
    void placeAndRemoveRequireAMatchingVerifiedRealm() {
        PlayerMock owner = admin("Owner");
        target = k.survival.getBlockAt(5, 64, 5);
        target.setType(org.bukkit.Material.CHEST);
        run(owner, "admin place oneblock:starter");
        k.tick(2);
        assertTrue(store.all().isEmpty(), "a OneBlock crate cannot be placed in a Survival world");
        run(owner, "admin place common");
        k.tick(2);
        assertEquals(1, store.all().size());
        assertEquals(RewardRealm.SURVIVAL, store.all().get(0).realm());
        run(owner, "admin remove");
        k.tick(2);
        assertTrue(store.all().isEmpty());
        // in the lobby nothing can be placed at all
        PlayerMock lobbyOwner = admin("LobbyOwner");
        lobbyOwner.teleport(k.lobby.getSpawnLocation());
        k.transitions.begin(lobbyOwner);
        k.kit.clock.advanceSeconds(3);
        run(lobbyOwner, "admin place common");
        k.tick(2);
        assertTrue(store.all().isEmpty());
    }

    @Test
    void tabCompleteOnlyOffersAdminToAdmins() {
        PlayerMock p = k.player("Alex", k.survival);
        assertFalse(cmd.onTabComplete(p, dummy, "crates", new String[]{""}).contains("admin"));
        PlayerMock o = admin("Owner");
        assertTrue(cmd.onTabComplete(o, dummy, "crates", new String[]{""}).contains("admin"));
        assertNotNull(cmd.onTabComplete(o, dummy, "crates", new String[]{"preview", "com"}));
        assertTrue(cmd.onTabComplete(o, dummy, "crates", new String[]{"preview", "com"}).contains("common"));
    }

    @SuppressWarnings("unused")
    private static UUID unused() {
        return null;
    }
}
