package dev.worldforge.people.mc;

/**
 * Shared order/role policy for magic and physical combat decisions.
 * This class is deliberately pure: adapters provide verified spell metadata and world context,
 * while the policy decides whether an action is legal for the current command.
 */
final class TacticalAbilityPolicy {
    enum Kind { OFFENSIVE, CONTROL, HEALING, DEFENSIVE, SUPPORT }
    enum Role { MELEE, RANGED, CAVALRY, SUPPORT, MAGE, SIEGE, UNKNOWN }

    record Context(double healthFraction, double targetHealthFraction,
                   int nearbyEnemies, int nearbyAllies,
                   double distanceToTarget, double effectiveRange, boolean targetValid,
                   boolean areaWouldHitAlly) {
        Context(double healthFraction, int nearbyEnemies, int nearbyAllies,
                double distanceToTarget, double effectiveRange, boolean targetValid,
                boolean areaWouldHitAlly) {
            this(healthFraction, healthFraction, nearbyEnemies, nearbyAllies,
                    distanceToTarget, effectiveRange, targetValid, areaWouldHitAlly);
        }
        Context {
            healthFraction = Double.isFinite(healthFraction)
                    ? Math.max(0.0D, Math.min(1.0D, healthFraction)) : 1.0D;
            targetHealthFraction = Double.isFinite(targetHealthFraction)
                    ? Math.max(0.0D, Math.min(1.0D, targetHealthFraction)) : 1.0D;
            nearbyEnemies = Math.max(0, nearbyEnemies);
            nearbyAllies = Math.max(0, nearbyAllies);
            distanceToTarget = Double.isFinite(distanceToTarget) ? Math.max(0.0D, distanceToTarget) : Double.MAX_VALUE;
            effectiveRange = Double.isFinite(effectiveRange) ? Math.max(0.0D, effectiveRange) : 0.0D;
        }
    }

    enum CombatAction { HEAL, DEFEND, DODGE, SPELL, RANGED, MELEE, HOLD }

    private TacticalAbilityPolicy() {}

    /**
     * Deterministic shared combat choice. This is a policy decision only; the owning
     * Epic Fight/weapon/spell adapter must confirm that its action is actually executable.
     */
    static CombatAction chooseCombatAction(Role role, Context context, String order,
                                           boolean canHeal, boolean canDefend, boolean canDodge,
                                           boolean canCast, boolean hasRangedWeapon, boolean hasMeleeWeapon) {
        if (context == null) return CombatAction.HOLD;
        boolean threatened = context.nearbyEnemies() > 0;
        boolean injured = context.healthFraction() < 0.65D;
        boolean outnumbered = context.nearbyEnemies() > context.nearbyAllies();
        String normalized = normalize(order == null ? "" : order);

        if (canHeal && injured && (role == Role.SUPPORT || role == Role.MAGE || role == Role.UNKNOWN)
                && mayUse(Kind.HEALING, order)) return CombatAction.HEAL;
        // A defensive animation is a response to an actual nearby threat, not a
        // health-state idle action. This avoids permanent guarding while out of combat.
        if (threatened && canDefend && (injured || outnumbered)
                && mayUse(Kind.DEFENSIVE, order))
            return CombatAction.DEFEND;
        // MOVE/STOP/RETREAT must not trigger evasive movement without an attacker.
        if (threatened && (normalized.equals("RETREAT") || normalized.equals("MOVE")
                || normalized.equals("STOP")) && canDodge)
            return CombatAction.DODGE;
        if (!threatened || !context.targetValid()) return CombatAction.HOLD;

        boolean offensiveAllowed = mayUse(Kind.OFFENSIVE, order);
        if (offensiveAllowed && canCast && context.distanceToTarget() <= context.effectiveRange()
                && !context.areaWouldHitAlly()
                && (role == Role.MAGE || context.distanceToTarget() > 4.0D))
            return CombatAction.SPELL;
        if (offensiveAllowed && hasRangedWeapon && context.distanceToTarget() > 4.0D)
            return CombatAction.RANGED;
        if (offensiveAllowed && hasMeleeWeapon) return CombatAction.MELEE;
        return CombatAction.HOLD;
    }

    static boolean mayUse(Kind kind, String order) {
        if (kind == null) return false;
        if (order == null || order.isBlank()) return true;
        return switch (normalize(order)) {
            case "ATTACK", "ATTACK_MOVE", "PATROL" -> true;
            case "HOLD", "GUARD" -> kind != Kind.OFFENSIVE;
            case "FOLLOW" -> kind == Kind.HEALING || kind == Kind.DEFENSIVE || kind == Kind.SUPPORT;
            case "RETREAT" -> kind == Kind.HEALING || kind == Kind.DEFENSIVE;
            case "MOVE", "STOP", "REFORM" -> kind == Kind.HEALING || kind == Kind.DEFENSIVE;
            default -> false;
        };
    }

    /** Positive incoming damage interrupts a queued combo; zero-damage contacts do not. */
    static boolean shouldInterruptCombo(float incomingDamage) {
        return Float.isFinite(incomingDamage) && incomingDamage > 0.0F;
    }

    /** Directional shield gate; GUARD is an explicit requirement, not a passive shield aura. */
    static boolean shouldBlockIncomingHit(double facingDot, boolean shieldAvailable,
                                          boolean guardActive, boolean bypassesShield) {
        return guardActive && shieldAvailable && !bypassesShield
                && Double.isFinite(facingDot) && facingDot >= 0.5D;
    }

    /** Bounded duration used by the parry reaction; zero/negative values never stun. */
    static int parryStunTicks(int configuredTicks) {
        return Math.max(0, Math.min(40, configuredTicks));
    }

    /** Weapon-family response tuning; MAQAN owns the stun lease, not the animation adapter. */
    static int parryStunTicks(WeaponCombatProfile attackerWeapon) {
        if (attackerWeapon == null) return 10;
        int base = switch (attackerWeapon.family()) {
            case DAGGER, BOW, CROSSBOW, FIREARM, UNARMED -> 8;
            case SWORD -> 12;
            case GREAT_WEAPON -> 18;
            case POLEARM, TRIDENT -> 14;
            case AXE -> 18;
            case MACE -> 18;
            case GENERIC -> 10;
        };
        return parryStunTicks(base + (attackerWeapon.twoHanded() ? 2 : 0));
    }

    /** Parry requires a fresh guard input, a held shield, a frontal melee strike and no bypass tag. */
    static boolean shouldParryIncomingHit(double facingDot, boolean shieldAvailable,
                                          boolean parryWindowActive, boolean directMeleeHit,
                                          boolean bypassesShield) {
        return parryWindowActive && directMeleeHit
                && shouldBlockIncomingHit(facingDot, shieldAvailable, true, bypassesShield);
    }

    /** Compatibility overload for policy callers that explicitly model an active guard. */
    static boolean shouldBlockIncomingHit(double facingDot, boolean shieldAvailable, boolean bypassesShield) {
        return shouldBlockIncomingHit(facingDot, shieldAvailable, true, bypassesShield);
    }

    static boolean mayStartOffensiveCast(String order) { return mayUse(Kind.OFFENSIVE, order); }
    static boolean mayContinueOffensiveCast(String order) { return mayStartOffensiveCast(order); }

    /** Selects whether a known action is useful now; unknown spell metadata must not be guessed. */
    static boolean shouldUse(Kind kind, Role role, Context context, String order) {
        if (context == null || !mayUse(kind, order)) return false;
        if (kind == Kind.OFFENSIVE || kind == Kind.CONTROL) {
            if (!context.targetValid() || context.nearbyEnemies() == 0) return false;
            if (context.distanceToTarget() > context.effectiveRange()) return false;
            if (context.areaWouldHitAlly()) return false;
            return role != Role.SUPPORT || kind == Kind.CONTROL;
        }
        if (kind == Kind.HEALING)
            return context.targetValid() && context.targetHealthFraction() < 0.80D
                    && (role == Role.SUPPORT || role == Role.MAGE
                    || role == Role.UNKNOWN);
        if (kind == Kind.DEFENSIVE)
            return context.nearbyEnemies() > 0
                    && (context.healthFraction() < 0.65D
                    || context.nearbyEnemies() > context.nearbyAllies());
        return kind == Kind.SUPPORT && (role == Role.SUPPORT || role == Role.MAGE || role == Role.UNKNOWN);
    }



    /** Only approach a patient from the healer's own squad, within a short leash, when not engaged. */
    static boolean shouldApproachHealingPatient(double distance, double effectiveRange,
                                                boolean sameSquad, boolean threatened) {
        return shouldApproachHealingPatient(distance, effectiveRange, sameSquad, threatened, false);
    }

    /** Do not send a support unit through a hostile corridor, even when its own target is clear. */
    static boolean shouldApproachHealingPatient(double distance, double effectiveRange,
                                                boolean sameSquad, boolean threatened,
                                                boolean hostileInCorridor) {
        return sameSquad && !threatened && !hostileInCorridor
                && Double.isFinite(distance) && Double.isFinite(effectiveRange)
                && effectiveRange >= 0.0D && distance > effectiveRange
                && distance <= Math.min(40.0D, effectiveRange + 6.0D);
    }

    /** Emergency displacement is limited to a live nearby threat and an active squad patient. */
    static boolean shouldDisplaceHealer(double distanceToThreat, boolean sameSquad,
                                        boolean threatAlive, boolean navigationAvailable) {
        return sameSquad && threatAlive && navigationAvailable
                && Double.isFinite(distanceToThreat) && distanceToThreat >= 0.0D
                && distanceToThreat <= 10.0D;
    }

    /** Pause an out-of-range medical approach while the healer is personally threatened. */
    static boolean shouldPauseHealingApproach(double distance, double effectiveRange,
                                              boolean sameSquad, boolean threatened) {
        return sameSquad && threatened && Double.isFinite(distance)
                && Double.isFinite(effectiveRange) && distance > Math.max(0.0D, effectiveRange);
    }

    /** A blocked direct corridor is acceptable when navigation has a reachable detour. */
    static boolean shouldUseHealingDetour(boolean pathReachable, boolean threatened,
                                          boolean sameSquad) {
        return pathReachable && !threatened && sameSquad;
    }

    /** A rotated same-squad frontline casualty outranks ordinary wounded allies. */
    static boolean prioritizeRotatedPatient(boolean woundedRotation, boolean sameSquad) {
        return woundedRotation && sameSquad;
    }

    /** Conservative friendly-fire gate for known area attacks. */
    static boolean areaAttackSafe(int nearbyAlliesInArea, boolean includesCaster) {
        return Math.max(0, nearbyAlliesInArea) == 0 && !includesCaster;
    }

    private static String normalize(String order) {
        return order.trim().toUpperCase(java.util.Locale.ROOT);
    }
}
