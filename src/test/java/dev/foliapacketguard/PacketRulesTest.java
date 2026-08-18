package dev.foliapacketguard;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PacketRulesTest {
    private static final GuardConfig CONFIG = new GuardConfig(
            29999984, -2048, 2048, 32,
            400, 80, 100, 240, 240, 48, 100, 400, 300, 240, 300,
            160, 30, 60, 2048, 240, 80,
            30, 3, 10, "blocked",
            true, 15, 10, false, 30, 3, 72, true, 3, 300);

    @Test void rejectsNonFiniteAndOutOfBoundsCoordinates() {
        assertTrue(PacketRules.invalidPosition(Double.NaN, 64, 0, CONFIG));
        assertTrue(PacketRules.invalidPosition(Double.NEGATIVE_INFINITY, 64, 0, CONFIG));
        assertTrue(PacketRules.invalidPosition(30_000_000, 64, 0, CONFIG));
        assertFalse(PacketRules.invalidPosition(231.5, 71, 252.7, CONFIG));
    }

    @Test void rejectsInvalidRotation() {
        assertTrue(PacketRules.invalidRotation(Float.NaN, 0));
        assertTrue(PacketRules.invalidRotation(0, 91));
        assertFalse(PacketRules.invalidRotation(180, -90));
    }

    @Test void rejectsRemoteBlockInteractions() {
        assertTrue(PacketRules.invalidInteractionDistance(100, 64, 100, 10_249_792, 255, 9_934_000, 16));
        assertFalse(PacketRules.invalidInteractionDistance(100, 64, 100, 105, 65, 105, 16));
        assertTrue(PacketRules.invalidInteractionDistance(100, 64, 100, Double.NaN, 65, 105, 16));
    }

    @Test void acceptsVanillaContainerButtonsUsedByInventorySorting() {
        for (int button = 0; button <= 10; button++) {
            assertTrue(PacketRules.validContainerButton(button));
        }
        assertFalse(PacketRules.validContainerButton(-1));
        assertFalse(PacketRules.validContainerButton(11));
        assertFalse(PacketRules.validContainerButton(127));
    }

    @Test void onlyBlockBreakingActionsUsePacketBlockPosition() {
        assertTrue(PacketRules.playerActionUsesBlockPosition("START_DESTROY_BLOCK"));
        assertTrue(PacketRules.playerActionUsesBlockPosition("ABORT_DESTROY_BLOCK"));
        assertTrue(PacketRules.playerActionUsesBlockPosition("STOP_DESTROY_BLOCK"));
        assertFalse(PacketRules.playerActionUsesBlockPosition("RELEASE_USE_ITEM"));
        assertFalse(PacketRules.playerActionUsesBlockPosition("DROP_ITEM"));
        assertFalse(PacketRules.playerActionUsesBlockPosition("DROP_ALL_ITEMS"));
        assertFalse(PacketRules.playerActionUsesBlockPosition("SWAP_ITEM_WITH_OFFHAND"));
    }

    @Test void detectsNestedAndRepeatedCommandComplexity() {
        assertTrue(PacketRules.commandComplexity("msg @a[nbt={a:[[[[[[]]]]]]}]") > 20);
        assertTrue(PacketRules.commandComplexity("mv ^(.*.*.*.*.*.*.*.*.*.++)$^") > 20);
        assertTrue(PacketRules.commandComplexity("spawn") < 5);
    }

    @Test void highCompatibilityLimitsAllowAuxiliaryModBursts() {
        ConnectionState movement = new ConnectionState();
        long start = System.nanoTime();
        for (int i = 0; i < CONFIG.movementBurst(); i++) {
            assertFalse(movement.exceeds("movement", CONFIG.movementBurst(),
                    CONFIG.movementBurstWindowMillis() * 1_000_000L, start + i));
        }
        assertTrue(movement.exceeds("movement", CONFIG.movementBurst(),
                CONFIG.movementBurstWindowMillis() * 1_000_000L, start + CONFIG.movementBurst()));

        ConnectionState inventory = new ConnectionState();
        for (int i = 0; i < 200; i++) {
            assertFalse(inventory.exceeds("inventory", CONFIG.inventoryPerSecond(), start + i));
        }
        for (int i = 200; i <= CONFIG.inventoryPerSecond(); i++) {
            boolean exceeded = inventory.exceeds("inventory", CONFIG.inventoryPerSecond(), start + i);
            assertEquals(i == CONFIG.inventoryPerSecond(), exceeded);
        }
    }

    @Test void distinguishesRateViolationsFromInvalidFields() {
        assertTrue(NettyUseItemOnGuard.isRateViolation("ServerLagger/Window 容器洪泛"));
        assertFalse(NettyUseItemOnGuard.isRateViolation("ServerLagger/InvalidClickSlot：容器字段非法"));
        assertFalse(NettyUseItemOnGuard.isRateViolation(null));
    }

    @Test void rateViolationsNeedSustainedHitsBeforeKickScore() {
        ConnectionState state = new ConnectionState();
        long start = System.nanoTime();
        for (int score = 5; score < CONFIG.kickScore(); score += 5) {
            assertEquals(score, state.addViolation(5, "洪泛", CONFIG, start));
        }
        assertEquals(CONFIG.kickScore(), state.addViolation(5, "洪泛", CONFIG, start));
    }

    @Test void rateWindowResetsAndScoreDecays() {
        ConnectionState state = new ConnectionState();
        long start = System.nanoTime();
        assertFalse(state.exceeds("move", 2, start));
        assertFalse(state.exceeds("move", 2, start + 1));
        assertTrue(state.exceeds("move", 2, start + 2));
        assertFalse(state.exceeds("move", 2, start + 1_100_000_000L));
        assertFalse(state.exceeds("interact-burst", 2, 50_000_000L, start));
        assertFalse(state.exceeds("interact-burst", 2, 50_000_000L, start + 1));
        assertTrue(state.exceeds("interact-burst", 2, 50_000_000L, start + 2));
        assertFalse(state.exceeds("interact-burst", 2, 50_000_000L, start + 60_000_000L));
        state.addViolation(5, "test", CONFIG, start);
        assertEquals(0, state.score(CONFIG, start + 2_100_000_000L));
    }
}
