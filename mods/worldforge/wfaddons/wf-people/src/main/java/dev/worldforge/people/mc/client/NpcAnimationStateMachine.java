package dev.worldforge.people.mc.client;

/**
 * Client presentation state machine driven by authoritative vanilla/MAQAN entity signals.
 * It does not own combat or movement: it only turns those signals into stable visual states.
 */
public final class NpcAnimationStateMachine {
    public static final int ATTACK_MIN_TICKS = 10;
    public static final int HURT_MIN_TICKS = 8;

    public enum State {
        IDLE("idle"), WALK("walk"), RUN("run"), WORK("work"),
        ATTACK("attack"), HURT("hurt"), DEATH("death");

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
    private boolean terminal;

    public Frame update(long gameTick, boolean dead, boolean hurt, boolean attack,
                        boolean working, double horizontalSpeedSqr) {
        boolean attackStarted = attack && !previousAttackSignal;
        previousAttackSignal = attack;

        if (dead) {
            terminal = true;
            transition(State.DEATH, gameTick);
            return frame(gameTick);
        }
        if (terminal) return frame(gameTick);

        if (hurt) {
            transition(State.HURT, gameTick);
            return frame(gameTick);
        }
        if (state == State.HURT && elapsed(gameTick) < HURT_MIN_TICKS)
            return frame(gameTick);

        if (attackStarted) {
            transition(State.ATTACK, gameTick);
            return frame(gameTick);
        }
        if (state == State.ATTACK && elapsed(gameTick) < ATTACK_MIN_TICKS)
            return frame(gameTick);

        State locomotion = working ? State.WORK
                : horizontalSpeedSqr > 0.0064D ? State.RUN
                : horizontalSpeedSqr > 0.0004D ? State.WALK
                : State.IDLE;
        transition(locomotion, gameTick);
        return frame(gameTick);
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
