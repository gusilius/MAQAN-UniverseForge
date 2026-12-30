package dev.worldforge.people.mc.client;

/**
 * Client presentation state machine driven by authoritative vanilla/MAQAN entity signals.
 * It does not own combat or movement: it only turns those signals into stable visual states.
 */
public final class NpcAnimationStateMachine {
    public static final int ATTACK_MIN_TICKS = 10;
    public static final int HURT_MIN_TICKS = 8;
    public static final int STUN_MIN_TICKS = 8;

    public enum State {
        IDLE("idle"), WALK("walk"), RUN("run"), WORK("work"),
        ATTACK("attack"), ATTACK_HIT("attack_hit"), STUN("stun"), HURT("hurt"), DEATH("death");

        private final String semanticId;
        State(String semanticId) { this.semanticId = semanticId; }
        public String semanticId() { return semanticId; }
    }

    public record Frame(State state, long elapsedTicks, boolean terminal) {
        public String semanticId() { return state.semanticId(); }
        public float elapsedSeconds() { return elapsedTicks / 20.0F; }
    }

    private State state = State.IDLE;
    private long enteredAtTick;
    private boolean previousAttackSignal;
    private int lastAttackSequence;
    private int lastHitSequence;
    private int lastStunSequence;
    private boolean terminal;
    private int activeOneShotDuration = ATTACK_MIN_TICKS;

    public Frame update(long gameTick, boolean dead, boolean hurt, boolean attack,
                        boolean working, double horizontalSpeedSqr) {
        return update(gameTick, dead, hurt, attack, working, horizontalSpeedSqr, 0, 0);
    }

    public Frame update(long gameTick, boolean dead, boolean hurt, boolean attack,
                        boolean working, double horizontalSpeedSqr,
                        int attackDurationTicks, int hurtDurationTicks) {
        boolean attackStarted = attack && !previousAttackSignal;
        previousAttackSignal = attack;
        return updateSignals(gameTick, dead, false, false, hurt, attackStarted, false, working,
                horizontalSpeedSqr, attackDurationTicks, 0, 0, hurtDurationTicks);
    }

    /** Event-sequence path used by WFNpc; does not depend on a one-tick swing boolean. */
    public Frame updateEvents(long gameTick, boolean dead, boolean hurt,
                              int attackSequence, int confirmedHitSequence,
                              boolean working, double horizontalSpeedSqr,
                              int attackDurationTicks, int hurtDurationTicks) {
        return updateEvents(gameTick, dead, false, hurt, attackSequence, confirmedHitSequence,
                working, horizontalSpeedSqr, attackDurationTicks, 0, hurtDurationTicks);
    }

    public Frame updateEvents(long gameTick, boolean dead, boolean hurt,
                              int attackSequence, int confirmedHitSequence,
                              boolean working, double horizontalSpeedSqr,
                              int attackDurationTicks, int hitDurationTicks, int hurtDurationTicks) {
        return updateEvents(gameTick, dead, false, hurt, attackSequence, confirmedHitSequence,
                working, horizontalSpeedSqr, attackDurationTicks, hitDurationTicks, hurtDurationTicks);
    }

    /** Backward-compatible stun-aware path; callers without a stun sequence still get edge detection. */
    public Frame updateEvents(long gameTick, boolean dead, boolean stunned, boolean hurt,
                              int attackSequence, int confirmedHitSequence,
                              boolean working, double horizontalSpeedSqr,
                              int attackDurationTicks, int hitDurationTicks, int hurtDurationTicks) {
        return updateEvents(gameTick, dead, stunned, hurt, attackSequence, confirmedHitSequence,
                lastStunSequence + (stunned && state != State.STUN ? 1 : 0),
                working, horizontalSpeedSqr, attackDurationTicks, hitDurationTicks, 0, hurtDurationTicks);
    }

    /** Full event path; sequence changes restart a repeated stun animation without resetting its lease. */
    public Frame updateEvents(long gameTick, boolean dead, boolean stunned, boolean hurt,
                              int attackSequence, int confirmedHitSequence, int stunSequence,
                              boolean working, double horizontalSpeedSqr,
                              int attackDurationTicks, int hitDurationTicks,
                              int stunDurationTicks, int hurtDurationTicks) {
        boolean attackStarted = attackSequence != lastAttackSequence;
        boolean hitConfirmed = confirmedHitSequence != lastHitSequence;
        boolean stunStarted = stunSequence != lastStunSequence;
        lastAttackSequence = attackSequence;
        lastHitSequence = confirmedHitSequence;
        lastStunSequence = stunSequence;
        return updateSignals(gameTick, dead, stunned, stunStarted, hurt, attackStarted, hitConfirmed, working,
                horizontalSpeedSqr, attackDurationTicks, hitDurationTicks, stunDurationTicks, hurtDurationTicks);
    }

    private Frame updateSignals(long gameTick, boolean dead, boolean stunned, boolean stunStarted, boolean hurt,
                                boolean attackStarted, boolean hitConfirmed,
                                boolean working, double horizontalSpeedSqr,
                                int attackDurationTicks, int hitDurationTicks,
                                int stunDurationTicks, int hurtDurationTicks) {
        if (dead) {
            terminal = true;
            transition(State.DEATH, gameTick);
            return frame(gameTick);
        }
        if (terminal) return frame(gameTick);

        if (stunned) {
            if (stunStarted || state != State.STUN) restartOneShot(State.STUN, gameTick);
            activeOneShotDuration = Math.max(STUN_MIN_TICKS, Math.min(1200, stunDurationTicks));
            return frame(gameTick);
        }

        if (hurt) {
            transition(State.HURT, gameTick);
            activeOneShotDuration = Math.max(HURT_MIN_TICKS, Math.min(1200, hurtDurationTicks));
            return frame(gameTick);
        }
        if (state == State.STUN && elapsed(gameTick) < activeOneShotDuration)
            return frame(gameTick);
        if (state == State.HURT && elapsed(gameTick) < activeOneShotDuration)
            return frame(gameTick);

        if (hitConfirmed) {
            restartOneShot(State.ATTACK_HIT, gameTick);
            activeOneShotDuration = hitDurationTicks > 0
                    ? Math.max(1, Math.min(1200, hitDurationTicks)) : 4;
            return frame(gameTick);
        }
        if (state == State.ATTACK_HIT && elapsed(gameTick) < activeOneShotDuration)
            return frame(gameTick);

        if (attackStarted) {
            restartOneShot(State.ATTACK, gameTick);
            activeOneShotDuration = Math.max(ATTACK_MIN_TICKS, Math.min(1200, attackDurationTicks));
            return frame(gameTick);
        }
        if (state == State.ATTACK && elapsed(gameTick) < activeOneShotDuration)
            return frame(gameTick);

        State locomotion = working ? State.WORK
                : horizontalSpeedSqr > 0.0064D ? State.RUN
                : horizontalSpeedSqr > 0.0004D ? State.WALK
                : State.IDLE;
        transition(locomotion, gameTick);
        return frame(gameTick);
    }

    private void restartOneShot(State next, long gameTick) {
        state = next;
        enteredAtTick = gameTick;
    }

    private void transition(State next, long gameTick) {
        if (next != state) {
            state = next;
            enteredAtTick = gameTick;
        }
    }

    private long elapsed(long gameTick) {
        return Math.max(0L, gameTick - enteredAtTick);
    }

    private Frame frame(long gameTick) {
        return new Frame(state, elapsed(gameTick), terminal);
    }

    public State state() { return state; }
    public boolean terminal() { return terminal; }
}
