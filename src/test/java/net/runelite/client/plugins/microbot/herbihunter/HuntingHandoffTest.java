package net.runelite.client.plugins.microbot.herbihunter;

import net.runelite.api.coords.WorldPoint;
import net.runelite.api.Client;
import net.runelite.api.ChatMessageType;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;
import net.runelite.client.plugins.microbot.util.grandexchange.GrandExchangeSlots;
import net.runelite.client.plugins.microbot.util.grandexchange.GrandExchangeAction;
import net.runelite.client.plugins.microbot.util.grandexchange.GrandExchangeRequest;
import net.runelite.client.plugins.microbot.util.grandexchange.Rs2GrandExchange;
import net.runelite.client.plugins.microbot.util.grandexchange.models.GrandExchangeOfferDetails;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.Optional;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HuntingHandoffTest {
    private static final WorldPoint START = new WorldPoint(3741, 3805, 0);
    private static final WorldPoint GOAL = new WorldPoint(3735, 3807, 0);
    private static final String CLEAR = "herbiboar: leg finished, our own clicks take over";

    @Test
    void uncertainBuyDispatchWaitsForTheExplicitSlotInsteadOfRetrying() throws Exception {
        try (MockedStatic<Rs2GrandExchange> exchange = mockStatic(Rs2GrandExchange.class)) {
            HerbiboarScript script = new HerbiboarScript();
            try {
                set(script, "restockItem", "Stamina potion(4)");
                set(script, "restockAmount", 100);
                set(script, "restockPrice", 10000);
                GrandExchangeSlots slot = GrandExchangeSlots.values()[2];
                exchange.when(() -> Rs2GrandExchange.processOffer(any(GrandExchangeRequest.class))).thenReturn(false);
                script.submitRestockOffer(slot);
                exchange.verify(() -> Rs2GrandExchange.processOffer(argThat(r ->
                    r.getSlot() == slot && r.getAction() == GrandExchangeAction.BUY
                        && r.getQuantity() == 100 && r.getPrice() == 10000 && r.isExact())), times(1));
                Field step = HerbiboarScript.class.getDeclaredField("restockStep");
                step.setAccessible(true);
                assertEquals(HerbiboarScript.RestockStep.WAIT, step.get(script));
            } finally {
                script.disposeForUnload().shutdownNow();
            }
        }
    }

    @Test
    void offerReceiptRejectsReplacementAndCancelledOffersEvenDuringCollection() {
        GrandExchangeOfferDetails offer = mock(GrandExchangeOfferDetails.class);
        when(offer.getItemId()).thenReturn(12625);
        when(offer.getTotalQuantity()).thenReturn(100);
        when(offer.getPrice()).thenReturn(10000L);
        when(offer.getState()).thenReturn(GrandExchangeOfferState.BUYING);
        assertEquals(HerbiboarScript.RestockWait.WAIT,
            HerbiboarScript.observeRestockOffer(null, 12625, 100, 10000, false, 1000));
        assertEquals(HerbiboarScript.RestockWait.WAIT,
            HerbiboarScript.observeRestockOffer(offer, 12625, 100, 10000, false, 1000));
        assertEquals(HerbiboarScript.RestockWait.TIMED_OUT,
            HerbiboarScript.observeRestockOffer(offer, 12625, 100, 10000, false, 180001));
        when(offer.getState()).thenReturn(GrandExchangeOfferState.BOUGHT);
        when(offer.getQuantitySold()).thenReturn(100);
        assertEquals(HerbiboarScript.RestockWait.COLLECT,
            HerbiboarScript.observeRestockOffer(offer, 12625, 100, 10000, false, 1000));
        when(offer.getItemId()).thenReturn(995);
        assertEquals(HerbiboarScript.RestockWait.GONE,
            HerbiboarScript.observeRestockOffer(offer, 12625, 100, 10000, true, 1000));
        when(offer.getItemId()).thenReturn(12625);
        when(offer.getState()).thenReturn(GrandExchangeOfferState.CANCELLED_BUY);
        assertEquals(HerbiboarScript.RestockWait.GONE,
            HerbiboarScript.observeRestockOffer(offer, 12625, 100, 10000, true, 1000));
        assertEquals(HerbiboarScript.RestockWait.WAIT,
            HerbiboarScript.observeRestockOffer(null, 12625, 100, 10000, true, 1000));
        assertEquals(HerbiboarScript.RestockWait.TIMED_OUT,
            HerbiboarScript.observeRestockOffer(null, 12625, 100, 10000, true, 180001));
        when(offer.getState()).thenReturn(GrandExchangeOfferState.EMPTY);
        assertEquals(HerbiboarScript.RestockWait.DONE,
            HerbiboarScript.observeRestockOffer(offer, 12625, 100, 10000, true, 1000));
    }

    @Test
    void delayedSubmissionDoesNotTreatAnInitiallyEmptySlotAsRejected() {
        GrandExchangeOfferDetails offer = mock(GrandExchangeOfferDetails.class);
        when(offer.getState()).thenReturn(GrandExchangeOfferState.EMPTY);
        assertEquals(HerbiboarScript.RestockWait.WAIT,
            HerbiboarScript.observeSubmittedOffer(offer, 12625, 100, 10000, false, false, 6000));
        assertEquals(HerbiboarScript.RestockWait.TIMED_OUT,
            HerbiboarScript.observeSubmittedOffer(offer, 12625, 100, 10000, false, false, 180001));
        assertEquals(HerbiboarScript.RestockWait.GONE,
            HerbiboarScript.observeSubmittedOffer(offer, 12625, 100, 10000, false, true, 6000));
    }

    @Test
    void incompleteBoughtSnapshotCannotAuthorizeCollection() {
        GrandExchangeOfferDetails offer = mock(GrandExchangeOfferDetails.class);
        when(offer.getState()).thenReturn(GrandExchangeOfferState.BOUGHT);
        when(offer.getItemId()).thenReturn(12625);
        when(offer.getTotalQuantity()).thenReturn(100);
        when(offer.getPrice()).thenReturn(10000L);
        when(offer.getQuantitySold()).thenReturn(99);
        assertEquals(HerbiboarScript.RestockWait.GONE,
            HerbiboarScript.observeRestockOffer(offer, 12625, 100, 10000, false, 1000));
    }

    @Test
    void harvestReceiptUsesExactServerMessageAndNotNpcDisappearance() {
        String message = "You harvest herbs from the herbiboar, whereupon it escapes.";
        HerbiHunterPlugin plugin = new HerbiHunterPlugin();
        ChatMessage event = mock(ChatMessage.class);
        when(event.getMessage()).thenReturn(message);
        when(event.getType()).thenReturn(ChatMessageType.PUBLICCHAT);
        plugin.onChatMessage(event);
        assertEquals(0, plugin.getHarvestReceiptSequence());
        when(event.getType()).thenReturn(ChatMessageType.SPAM);
        plugin.onChatMessage(event);
        assertEquals(1, plugin.getHarvestReceiptSequence());
        when(event.getMessage()).thenReturn("The herbiboar escapes.");
        plugin.onChatMessage(event);
        assertEquals(1, plugin.getHarvestReceiptSequence());
        assertTrue(HerbiHunterPlugin.isHarvestReceipt(ChatMessageType.GAMEMESSAGE, message));
        assertTrue(HerbiHunterPlugin.isHarvestReceipt(ChatMessageType.MESBOX, message));
        assertEquals(HerbiboarScript.HarvestReceipt.WAIT, HerbiboarScript.harvestReceipt(1, 1, 7000, 7000, false));
        assertEquals(HerbiboarScript.HarvestReceipt.RETRY, HerbiboarScript.harvestReceipt(1, 1, 7000, 7000, true));
        assertEquals(HerbiboarScript.HarvestReceipt.CONFIRMED, HerbiboarScript.harvestReceipt(1, 2, 9000, 2000, false));
        assertEquals(HerbiboarScript.HarvestReceipt.EXPIRED, HerbiboarScript.harvestReceipt(1, 1, 20000, 1000, true));
        assertTrue(HerbiboarScript.sameHarvestTarget(42, START, 42, START));
        assertFalse(HerbiboarScript.sameHarvestTarget(42, START, 43, START));
        assertFalse(HerbiboarScript.sameHarvestTarget(42, START, 42, GOAL));
        assertFalse(HerbiboarScript.sameHarvestTarget(42, null, 42, null));
    }

    @Test
    void unknownOrIncompleteExchangeSnapshotNeverProvesAnEmptySlot() {
        GrandExchangeOffer empty = mock(GrandExchangeOffer.class);
        when(empty.getState()).thenReturn(GrandExchangeOfferState.EMPTY);
        assertNull(HerbiboarScript.snapshotRestockSlots(null, 3));
        assertNull(HerbiboarScript.snapshotRestockSlots(new GrandExchangeOffer[]{empty}, 3));
        assertNull(HerbiboarScript.snapshotRestockSlots(new GrandExchangeOffer[]{empty, null, empty}, 3));
        var snapshot = HerbiboarScript.snapshotRestockSlots(new GrandExchangeOffer[]{empty, empty, empty}, 3);
        assertNotNull(snapshot);
        assertEquals(GrandExchangeOfferState.EMPTY, snapshot[2].getState());
        assertFalse(HerbiboarScript.unresolvedPotionBuy(snapshot, 12625));
        assertTrue(HerbiboarScript.unresolvedPotionBuy(null, 12625));
    }

    @Test
    void cancelledBuyBlocksDuplicateAndSnapshotDoesNotFollowMutableOffer() {
        GrandExchangeOffer empty = mock(GrandExchangeOffer.class);
        when(empty.getState()).thenReturn(GrandExchangeOfferState.EMPTY);
        GrandExchangeOffer partial = mock(GrandExchangeOffer.class);
        when(partial.getItemId()).thenReturn(12625);
        when(partial.getState()).thenReturn(GrandExchangeOfferState.CANCELLED_BUY);
        when(partial.getQuantitySold()).thenReturn(10);
        when(partial.getTotalQuantity()).thenReturn(100);
        var snapshot = HerbiboarScript.snapshotRestockSlots(new GrandExchangeOffer[]{empty, partial, empty}, 3);
        assertNotNull(snapshot);
        when(partial.getState()).thenReturn(GrandExchangeOfferState.EMPTY);
        assertTrue(HerbiboarScript.unresolvedPotionBuy(snapshot, 12625));
        assertFalse(HerbiboarScript.unresolvedPotionBuy(snapshot, 12629));
        assertEquals(GrandExchangeOfferState.CANCELLED_BUY, snapshot[1].getState());
    }

    @Test
    void clearedOfferRequiresActualPurchasedStockBeforeAnotherPurchase() {
        assertFalse(HerbiboarScript.restockDeliveryConfirmed(-1, -1, 0, 100));
        assertFalse(HerbiboarScript.restockDeliveryConfirmed(80, 0, 0, 100));
        assertTrue(HerbiboarScript.restockDeliveryConfirmed(80, 80, 0, 100));
        assertTrue(HerbiboarScript.restockDeliveryConfirmed(100, -1, 0, 100));
        assertTrue(HerbiboarScript.restockDeliveryConfirmed(90, 0, 10, 100));
    }

    @Test
    void partialBankingProgressResetsFailureBudgetButOscillationDoesNot() {
        int retries = 0;
        int high = 0;
        for (int progress : new int[]{1, 5, 9, 13, 17, 21, 25}) {
            retries = HerbiboarScript.bankRetryCount(retries, progress, high, false);
            assertFalse(HerbiboarScript.outOfTries(retries));
            high = progress;
            retries++;
        }
        assertEquals(0, HerbiboarScript.bankRetryCount(1, 25, 25, true));
        assertEquals(2, HerbiboarScript.bankRetryCount(2, 21, 25, false));
        assertTrue(HerbiboarScript.outOfTries(HerbiboarScript.bankRetryCount(3, 25, 25, false)));
    }

    private static void set(HerbiboarScript script, String name, Object value) throws Exception {
        Field field = HerbiboarScript.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(script, value);
    }

    @Test
    void inactiveWalkerNeverClearsAgain() {
        try (MockedStatic<Rs2Walker> walker = mockStatic(Rs2Walker.class)) {
            HerbiboarScript.dropWalkerRoute();
            HerbiboarScript.releaseWalkerRoute(GOAL);
            walker.verify(() -> Rs2Walker.setTarget(null, CLEAR), never());
        }
    }

    @Test
    void completedLegDoesNotClearAnotherGoal() {
        try (MockedStatic<Rs2Walker> walker = mockStatic(Rs2Walker.class)) {
            walker.when(Rs2Walker::getCurrentTarget).thenReturn(START);
            HerbiboarScript.releaseWalkerRoute(GOAL);
            walker.verify(() -> Rs2Walker.setTarget(null, CLEAR), never());
            HerbiboarScript.releaseWalkerRoute(START);
            walker.verify(() -> Rs2Walker.setTarget(null, CLEAR), times(1));
        }
    }

    @Test
    void directWalkMustActuallyMoveTowardTargetOrObserveArrival() {
        assertFalse(HerbiboarScript.walkProgress(START, START, GOAL, false));
        assertFalse(HerbiboarScript.walkProgress(START, new WorldPoint(3742, 3805, 0), GOAL, false));
        assertFalse(HerbiboarScript.walkProgress(START, null, GOAL, false));
        assertTrue(HerbiboarScript.walkProgress(START, new WorldPoint(3739, 3805, 0), GOAL, false));
        assertTrue(HerbiboarScript.walkProgress(START, START, GOAL, true));
    }

    @Test
    void bankOpeningRetriesAreBoundedButMovementAndPauseAreNotFailures() {
        assertEquals(0, HerbiboarScript.bankOpenFailures(4, true, false, START, START));
        assertEquals(0, HerbiboarScript.bankOpenFailures(4, false, false, START, GOAL));
        assertEquals(4, HerbiboarScript.bankOpenFailures(4, false, true, START, START));
        assertEquals(5, HerbiboarScript.bankOpenFailures(4, false, false, START, START));
    }

    @Test
    void changedTrailTargetAtOldDeadlineIsNotAnUnansweredInteraction() throws Exception {
        try (MockedStatic<Microbot> microbot = mockStatic(Microbot.class)) {
            Client client = mock(Client.class);
            ClientThread thread = mock(ClientThread.class);
            microbot.when(Microbot::getClient).thenReturn(client);
            microbot.when(Microbot::getClientThread).thenReturn(thread);
            when(thread.runOnClientThreadOptional(any())).thenAnswer(c ->
                Optional.ofNullable(c.<Callable<?>>getArgument(0).call()));
            when(client.getTickCount()).thenReturn(100);
            HerbiboarScript script = new HerbiboarScript();
            try {
                Class<?> inFlightClass = Class.forName(
                    "net.runelite.client.plugins.microbot.herbihunter.HerbiboarScript$InFlight");
                Constructor<?> ctor = inFlightClass.getDeclaredConstructor(
                    WorldPoint.class, Object.class, int.class, String.class);
                ctor.setAccessible(true);
                Field pending = HerbiboarScript.class.getDeclaredField("inFlight");
                pending.setAccessible(true);
                pending.set(script, ctor.newInstance(GOAL, "same", 120, "Inspect " + GOAL));
                when(client.getTickCount()).thenReturn(1000);
                var waiting = HerbiboarScript.class.getDeclaredMethod("waitingOn", WorldPoint.class,
                    java.util.function.Supplier.class);
                waiting.setAccessible(true);
                assertEquals(false, waiting.invoke(script, START, (java.util.function.Supplier<Object>) () -> "same"));
                assertNull(pending.get(script));
                Field unanswered = HerbiboarScript.class.getDeclaredField("unansweredCount");
                unanswered.setAccessible(true);
                assertEquals(0, unanswered.getInt(script));
            } finally {
                script.disposeForUnload().shutdownNow();
            }
        }
    }
}
