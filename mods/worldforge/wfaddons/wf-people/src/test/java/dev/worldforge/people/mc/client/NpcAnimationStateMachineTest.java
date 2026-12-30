package dev.worldforge.people.mc.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NpcAnimationStateMachineTest {
    @Test void attackIsStartedBySwingEdgeAndReturnsToCurrentLocomotion() {
        var machine = new NpcAnimationStateMachine();
        assertEquals(NpcAnimationStateMachine.State.IDLE,
                machine.update(1, false, false, false, false, 0).state());
        assertEquals(NpcAnimationStateMachine.State.ATTACK,
                machine.update(2, false, false, true, false, 0).state());
        // Swinging can end before the one-shot animation has had time to play.
        assertEquals(NpcAnimationStateMachine.State.ATTACK,
                machine.update(5, false, false, false, false, 0).state());
        assertEquals(NpcAnimationStateMachine.State.WALK,
                machine.update(13, false, false, false, false, 0.001).state());
    }

    @Test void hurtInterruptsAttackAndHasAVisibleMinimumDuration() {
        var machine = new NpcAnimationStateMachine();
        machine.update(1, false, false, true, false, 0);
        assertEquals(NpcAnimationStateMachine.State.HURT,
                machine.update(2, false, true, true, false, 0).state());
        assertEquals(NpcAnimationStateMachine.State.HURT,
                machine.update(7, false, false, false, false, 0).state());
        assertEquals(NpcAnimationStateMachine.State.IDLE,
                machine.update(10, false, false, false, false, 0).state());
    }

    @Test void deathIsTerminalAndCannotBeOverriddenByMovementOrCombatSignals() {
        var machine = new NpcAnimationStateMachine();
        var death = machine.update(10, true, true, true, false, 1.0);
        assertEquals(NpcAnimationStateMachine.State.DEATH, death.state());
        assertTrue(death.terminal());
        assertEquals(NpcAnimationStateMachine.State.DEATH,
                machine.update(100, false, false, true, true, 1.0).state());
    }

    @Test void hurtHasPriorityOverNewAttackAndLocomotionResumesAfterAttack() {
        var machine = new NpcAnimationStateMachine();
        assertEquals(NpcAnimationStateMachine.State.RUN,
                machine.update(1, false, false, false, false, 0.01).state());
        assertEquals(NpcAnimationStateMachine.State.HURT,
                machine.update(2, false, true, true, false, 0.01).state());
        assertEquals(NpcAnimationStateMachine.State.RUN,
                machine.update(11, false, false, false, false, 0.01).state());
    }


    @Test void configuredOneShotDurationOverridesFallbackAndIsClamped() {
        var machine = new NpcAnimationStateMachine();
        machine.update(1, false, false, true, false, 0, 24, 0);
        assertEquals(NpcAnimationStateMachine.State.ATTACK,
                machine.update(20, false, false, false, false, 0, 24, 0).state());
        assertEquals(NpcAnimationStateMachine.State.IDLE,
                machine.update(25, false, false, false, false, 0, 24, 0).state());

        var hurt = new NpcAnimationStateMachine();
        hurt.update(1, false, true, false, false, 0, 0, 18);
        assertEquals(NpcAnimationStateMachine.State.HURT,
                hurt.update(18, false, false, false, false, 0, 0, 18).state());
        assertEquals(NpcAnimationStateMachine.State.IDLE,
                hurt.update(19, false, false, false, false, 0, 0, 18).state());
    }


    @Test void synchronizedAttackSequenceStartsExactlyOneAttackTransition() {
        var machine = new NpcAnimationStateMachine();
        assertEquals(NpcAnimationStateMachine.State.IDLE,
                machine.updateEvents(1, false, false, 0, 0, false, 0, 12, 0).state());
        assertEquals(NpcAnimationStateMachine.State.ATTACK,
                machine.updateEvents(2, false, false, 1, 0, false, 0, 12, 0).state());
        assertEquals(NpcAnimationStateMachine.State.ATTACK,
                machine.updateEvents(3, false, false, 1, 0, false, 0, 12, 0).state());
    }

    @Test void confirmedDamageHasItsOwnShortVisualState() {
        var machine = new NpcAnimationStateMachine();
        machine.updateEvents(1, false, false, 1, 0, false, 0, 20, 0);
        assertEquals(NpcAnimationStateMachine.State.ATTACK_HIT,
                machine.updateEvents(5, false, false, 1, 1, false, 0, 20, 0).state());
        assertEquals(NpcAnimationStateMachine.State.ATTACK_HIT,
                machine.updateEvents(8, false, false, 1, 1, false, 0, 20, 0).state());
        assertEquals(NpcAnimationStateMachine.State.IDLE,
                machine.updateEvents(9, false, false, 1, 1, false, 0, 20, 0).state());
    }


    @Test void configuredHitClipDurationIsRespectedAndRepeatedHitsRestartIt() {
        var machine = new NpcAnimationStateMachine();
        machine.updateEvents(1, false, false, 1, 1, false, 0, 20, 7, 0);
        assertEquals(NpcAnimationStateMachine.State.ATTACK_HIT,
                machine.updateEvents(5, false, false, 1, 1, false, 0, 20, 7, 0).state());
        assertEquals(NpcAnimationStateMachine.State.ATTACK_HIT,
                machine.updateEvents(6, false, false, 1, 2, false, 0, 20, 7, 0).state());
        assertEquals(NpcAnimationStateMachine.State.ATTACK_HIT,
                machine.updateEvents(12, false, false, 1, 2, false, 0, 20, 7, 0).state());
        assertEquals(NpcAnimationStateMachine.State.IDLE,
                machine.updateEvents(13, false, false, 1, 2, false, 0, 20, 7, 0).state());
    }

    @Test void synchronizedStunInterruptsAttackAndReturnsToLocomotion() {
        var machine = new NpcAnimationStateMachine();
        assertEquals(NpcAnimationStateMachine.State.ATTACK,
                machine.updateEvents(1, false, false, false, 1, 0, false, 0, 20, 0, 0).state());
        assertEquals(NpcAnimationStateMachine.State.STUN,
                machine.updateEvents(2, false, true, false, 1, 0, false, 0, 20, 0, 0).state());
        assertEquals(NpcAnimationStateMachine.State.STUN,
                machine.updateEvents(8, false, true, false, 1, 0, false, 0, 20, 0, 0).state());
        assertEquals(NpcAnimationStateMachine.State.IDLE,
                machine.updateEvents(14, false, false, false, 1, 0, false, 0, 20, 0, 0).state());
    }

    @Test void repeatedStunSequenceRestartsClipAndStunWinsOverHurt() {
        var machine = new NpcAnimationStateMachine();
        assertEquals(NpcAnimationStateMachine.State.STUN,
                machine.updateEvents(1, false, true, true, 0, 0, 1,
                        false, 0, 20, 0, 14, 8).state());
        assertEquals(NpcAnimationStateMachine.State.STUN,
                machine.updateEvents(8, false, true, false, 0, 0, 1,
                        false, 0, 20, 0, 14, 8).state());
        assertEquals(NpcAnimationStateMachine.State.STUN,
                machine.updateEvents(9, false, true, false, 0, 0, 2,
                        false, 0, 20, 0, 14, 8).state());
        assertEquals(0L, machine.updateEvents(9, false, true, false, 0, 0, 2,
                false, 0, 20, 0, 14, 8).elapsedTicks());
        assertEquals(NpcAnimationStateMachine.State.IDLE,
                machine.updateEvents(24, false, false, false, 0, 0, 2,
                        false, 0, 20, 0, 14, 8).state());
    }

    @Test void hurtAndDeathStillOverrideSynchronizedCombatEvents() {
        var machine = new NpcAnimationStateMachine();
        assertEquals(NpcAnimationStateMachine.State.HURT,
                machine.updateEvents(1, false, true, 1, 1, false, 0, 20, 0).state());
        assertEquals(NpcAnimationStateMachine.State.DEATH,
                machine.updateEvents(2, true, false, 2, 2, false, 0, 20, 0).state());
    }

    @Test void workAndIdleStatesAreSelectedFromExistingNpcSignals() {
        var machine = new NpcAnimationStateMachine();
        assertEquals(NpcAnimationStateMachine.State.WORK,
                machine.update(1, false, false, false, true, 0).state());
        assertEquals(NpcAnimationStateMachine.State.IDLE,
                machine.update(2, false, false, false, false, 0).state());
    }
}
