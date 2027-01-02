package dev.worldforge.troops.mc;

import dev.worldforge.troops.mc.client.CommandMode;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Server-authoritative compact Action HUD snapshot for the currently controlled unit. */
public record DirectCombatStatePacket(String unitId, float health, float maxHealth,
                                      double stamina, double maxStamina, double mana, double maxMana,
                                      List<Integer> cooldowns, List<String> abilities,
                                      List<String> effects, String weaponProfile, String controlProfile) {
    public DirectCombatStatePacket {
        unitId = unitId == null ? "" : unitId;
        health = finite(health); maxHealth = Math.max(1.0F, finite(maxHealth));
        maxStamina = Math.max(0.0D, finite(maxStamina));
        stamina = Math.min(maxStamina, finite(stamina));
        maxMana = Math.max(0.0D, finite(maxMana));
        mana = Math.min(maxMana, finite(mana));
        cooldowns = cooldowns == null ? List.of() : cooldowns.stream().limit(4)
                .map(value -> Math.max(0, Math.min(12000, value == null ? 0 : value))).toList();
        abilities = safeList(abilities, 4, 96);
        effects = safeList(effects, 8, 96);
        weaponProfile = safe(weaponProfile, 96);
        controlProfile = safe(controlProfile, 96);
        try { UUID.fromString(unitId); } catch (RuntimeException invalid) { unitId = ""; }
    }

    private static float finite(float value) { return Float.isFinite(value) ? Math.max(0.0F, value) : 0.0F; }
    private static double finite(double value) { return Double.isFinite(value) ? Math.max(0.0D, value) : 0.0D; }
    private static String safe(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }
    private static List<String> safeList(List<String> values, int maxCount, int maxLength) {
        if (values == null || values.isEmpty()) return List.of();
        return values.stream().limit(maxCount).map(value -> safe(value, maxLength)).toList();
    }

    public static void encode(DirectCombatStatePacket packet, FriendlyByteBuf buffer) {
        buffer.writeUtf(packet.unitId, 40);
        buffer.writeFloat(packet.health); buffer.writeFloat(packet.maxHealth);
        buffer.writeDouble(packet.stamina); buffer.writeDouble(packet.maxStamina);
        buffer.writeDouble(packet.mana); buffer.writeDouble(packet.maxMana);
        buffer.writeVarInt(packet.cooldowns.size());
        for (int cooldown : packet.cooldowns) buffer.writeVarInt(Math.max(0, Math.min(12000, cooldown)));
        buffer.writeVarInt(packet.abilities.size());
        for (String ability : packet.abilities) buffer.writeUtf(ability, 96);
        buffer.writeVarInt(packet.effects.size());
        for (String effect : packet.effects) buffer.writeUtf(effect, 96);
        buffer.writeUtf(packet.weaponProfile, 96);
        buffer.writeUtf(packet.controlProfile, 96);
    }

    public static DirectCombatStatePacket decode(FriendlyByteBuf buffer) {
        String id = buffer.readUtf(40);
        float health = buffer.readFloat(), maxHealth = buffer.readFloat();
        double stamina = buffer.readDouble(), maxStamina = buffer.readDouble();
        double mana = buffer.readDouble(), maxMana = buffer.readDouble();
        int cooldownCount = Math.max(0, Math.min(4, buffer.readVarInt()));
        List<Integer> cooldowns = new ArrayList<>(cooldownCount);
        for (int i = 0; i < cooldownCount; i++) cooldowns.add(Math.max(0, Math.min(12000, buffer.readVarInt())));
        int abilityCount = Math.max(0, Math.min(4, buffer.readVarInt()));
        List<String> abilities = new ArrayList<>(abilityCount);
        for (int i = 0; i < abilityCount; i++) abilities.add(buffer.readUtf(96));
        int effectCount = Math.max(0, Math.min(8, buffer.readVarInt()));
        List<String> effects = new ArrayList<>(effectCount);
        for (int i = 0; i < effectCount; i++) effects.add(buffer.readUtf(96));
        return new DirectCombatStatePacket(id, health, maxHealth, stamina, maxStamina, mana, maxMana,
                cooldowns, abilities, effects, buffer.readUtf(96), buffer.readUtf(96));
    }

    public static void handle(DirectCombatStatePacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> CommandMode.acceptDirectCombatState(packet)));
        context.setPacketHandled(true);
    }
}
