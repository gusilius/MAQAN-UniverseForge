package dev.worldforge.troops;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Replay-safe ordering for campaign death receipts and physical body cleanup. */
public final class CampaignDeathFinalizer {
    private CampaignDeathFinalizer() {}

    public static void finalizeDeath(String characterId, String entityId, int year, String cause,
                                     MilitaryDeathLedger ledger, BooleanSupplier persist,
                                     Predicate<MilitaryDeathLedger.Pending> complete,
                                     Consumer<String> discardBody) {
        Objects.requireNonNull(ledger, "ledger");
        Objects.requireNonNull(persist, "persist");
        Objects.requireNonNull(complete, "complete");
        Objects.requireNonNull(discardBody, "discardBody");
        String canonicalCharacter = characterId == null ? "" : characterId;
        if (!canonicalCharacter.isBlank() && !ledger.hasCompletedEntity(entityId)) {
            MilitaryDeathLedger.Pending pending = new MilitaryDeathLedger.Pending(
                    canonicalCharacter, entityId, Math.max(1, year), cause);
            ledger.stage(pending);
            if (!persist.getAsBoolean())
                throw new IllegalStateException("Could not durably stage campaign death " + entityId);
            if (!complete.test(pending))
                throw new IllegalStateException("Could not complete canonical Character death " + canonicalCharacter);
        }
        // Cleanup is mandatory on replay, even if the terminal tombstone already exists.
        discardBody.accept(entityId);
    }
}