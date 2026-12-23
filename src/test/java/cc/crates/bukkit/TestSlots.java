package cc.crates.bukkit;

import org.bukkit.event.inventory.InventoryType.SlotType;
import org.bukkit.inventory.InventoryView;

/** TEST-ONLY. MockBukkit 4 does not implement InventoryView.getSlotType (JUnit would report the test as SKIPPED). */
final class TestSlots {
    private TestSlots() {
    }

    /** As on a real server: top-inventory slots are CONTAINER; the player's storage rows CONTAINER, the hotbar QUICKBAR. */
    static SlotType of(InventoryView view, int rawSlot) {
        int top = view.getTopInventory().getSize();
        return rawSlot < top || rawSlot - top < 27 ? SlotType.CONTAINER : SlotType.QUICKBAR;
    }
}
