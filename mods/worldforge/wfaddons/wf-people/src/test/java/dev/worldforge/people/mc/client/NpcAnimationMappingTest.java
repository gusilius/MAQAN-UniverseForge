package dev.worldforge.people.mc.client;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NpcAnimationMappingTest {
    @Test void parsesSpeedAndLoopModePerSemanticState() {
        Map<String, NpcAnimationMapping.Playback> mappings =
                NpcAnimationMapping.parsePlayback("idle=Idle@0.85@loop,attack=Slash@1.2@once");
        assertEquals("Idle", mappings.get("idle").clip());
        assertEquals(0.85F, mappings.get("idle").speed(), 0.0001F);
        assertTrue(mappings.get("idle").loop());
        assertEquals("Slash", mappings.get("attack").clip());
        assertEquals(1.2F, mappings.get("attack").speed(), 0.0001F);
        assertFalse(mappings.get("attack").loop());
        assertEquals(80, mappings.get("attack").priority());
    }

    @Test void preservesLegacyClipOnlyMappingsWithStateDefaults() {
        var mappings = NpcAnimationMapping.parsePlayback("idle=Idle,attack=Swing");
        assertTrue(mappings.get("idle").loop());
        assertFalse(mappings.get("attack").loop());
        assertEquals("Swing", NpcAnimationMapping.parse("attack=Swing").get("attack"));
    }

    @Test void serializesAndRestoresPlaybackSettings() {
        var parsed = NpcAnimationMapping.parsePlayback("attack=Slash@1.35@once,idle=Rest@0.9@loop");
        String saved = NpcAnimationMapping.serializePlayback(parsed);
        var restored = NpcAnimationMapping.parsePlayback(saved);
        assertEquals(parsed.get("attack"), restored.get("attack"));
        assertEquals(parsed.get("idle"), restored.get("idle"));
    }

    @Test void rejectsInvalidSpeedModeDuplicateStateAndUnsafeClipNames() {
        assertThrows(IllegalArgumentException.class, () -> NpcAnimationMapping.parsePlayback("idle=Idle@0"));
        assertThrows(IllegalArgumentException.class, () -> NpcAnimationMapping.parsePlayback("idle=Idle@5"));
        assertThrows(IllegalArgumentException.class, () -> NpcAnimationMapping.parsePlayback("idle=Idle@1@forever"));
        assertThrows(IllegalArgumentException.class, () -> NpcAnimationMapping.parsePlayback("idle=Idle,idle=Rest"));
        assertThrows(IllegalArgumentException.class, () -> NpcAnimationMapping.parsePlayback("idle=../private"));
    }

    @Test void supportsConfirmedHitAsOneShotBetweenAttackAndHurt() {
        var hit = NpcAnimationMapping.parsePlayback("attack_hit=Impact@1.1@once").get("attack_hit");
        assertEquals("Impact", hit.clip());
        assertFalse(hit.loop());
        assertTrue(NpcAnimationMapping.priority("hurt") > NpcAnimationMapping.priority("attack_hit"));
        assertTrue(NpcAnimationMapping.priority("attack_hit") > NpcAnimationMapping.priority("attack"));
    }

    @Test void stunUsesOneShotClipAndOverridesCombatButNotDeath() {
        var parsed = NpcAnimationMapping.parsePlayback("stun=Stagger@1.15@once");
        assertEquals("Stagger", parsed.get("stun").clip());
        assertFalse(parsed.get("stun").loop());
        assertTrue(NpcAnimationMapping.priority("death") > NpcAnimationMapping.priority("stun"));
        assertTrue(NpcAnimationMapping.priority("stun") > NpcAnimationMapping.priority("hurt"));
    }

    @Test void assignsHigherPriorityToInterruptingStates() {
        assertTrue(NpcAnimationMapping.priority("death") > NpcAnimationMapping.priority("hurt"));
        assertTrue(NpcAnimationMapping.priority("hurt") > NpcAnimationMapping.priority("attack"));
        assertTrue(NpcAnimationMapping.priority("attack") > NpcAnimationMapping.priority("walk"));
    }
}
