package dev.worldforge.court;

import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.CharacterStats;
import dev.worldforge.people.Courts;
import dev.worldforge.people.Role;
import dev.worldforge.people.RoleDefs;

import java.util.*;

/**
 * Совет государства: каждая роль с полем council в JSON даёт государству прирост по характеристике носителя (как советники CK3).
 * Правитель добавляет половину своих характеристик ко всем статьям. Результат пригоден для других аддонов: {@link CourtSim#syncProps}
 * пишет его в свойства государства "council.<ключ>".
 */
public final class Council {
    private Council() {}

    public static final class Seat {
        public final Role role;
        public final String holderId;
        public final String holderName;
        public final String holderGender;
        public final int holderBirthYear;
        public final List<String> holderTraits;
        public final int value;
        public final String attr;

        Seat(Role role, String holderId, String holderName, String holderGender,
             int holderBirthYear, List<String> holderTraits, int value, String attr) {
            this.role = role; this.holderId = holderId; this.holderName = holderName;
            this.holderGender = holderGender; this.holderBirthYear = holderBirthYear;
            this.holderTraits = List.copyOf(holderTraits); this.value = value; this.attr = attr;
        }
        public boolean occupied() { return holderId != null && !holderId.isBlank(); }

        public String attrName() { for (int i = 0; i < CharacterStats.ATTRS.length; i++) if (CharacterStats.ATTRS[i].equals(attr)) return CharacterStats.ATTR_NAMES[i]; return attr; }
    }

    public static final Map<String, String> EFFECT_NAMES = new LinkedHashMap<>();

    static {
        EFFECT_NAMES.put("income_pct", "доход, %");
        EFFECT_NAMES.put("levy_pct", "ополчение, %");
        EFFECT_NAMES.put("commander", "умение полководцев");
        EFFECT_NAMES.put("vassal_opinion", "мнение вассалов");
        EFFECT_NAMES.put("ai_accept", "склонность к договорам");
        EFFECT_NAMES.put("plot_defense", "защита от козней, %");
        EFFECT_NAMES.put("scheme_power", "сила своих козней");
        EFFECT_NAMES.put("fort_days", "дни осады крепостей");
        EFFECT_NAMES.put("unrest_pct", "беспорядки, %");
    }

    public static List<Seat> seats(CharacterRegistry reg, RoleDefs defs, String realm) {
        List<Seat> out = new ArrayList<>();
        for (Role r : defs.all()) {
            if (r.councilAttr.isEmpty() || !r.per.equals("realm")) continue;
            List<String> holders = reg.holderIds(r.id, Courts.realmPlace(realm));
            String holderId = holders.isEmpty() ? "" : holders.get(0);
            if (holderId.isBlank()) { out.add(new Seat(r, "", "", "", 0, List.of(), 0, r.councilAttr)); continue; }
            try (var lease = reg.acquire(holderId)) {
                if (lease == null) { out.add(new Seat(r, "", "", "", 0, List.of(), 0, r.councilAttr)); continue; }
                Character h = lease.get();
                out.add(new Seat(r, h.id, h.name, h.gender, h.birthYear, CharacterStats.traits(h), CharacterStats.value(h, r.councilAttr), r.councilAttr));
            }
        }
        return out;
    }

    /** Эффект за пустое место 0; за носителя - (характеристика - 5) за единицу из JSON (ниже 5 - штраф), плюс половина правителя. */
    public static Map<String, Double> effects(CharacterRegistry reg, RoleDefs defs, String realm) {
        Map<String, Double> m = new LinkedHashMap<>();
        Role rulerRole = defs.ruler();
        String rulerId = "";
        if (rulerRole != null) { List<String> ids = reg.holderIds(rulerRole.id, Courts.realmPlace(realm)); if (!ids.isEmpty()) rulerId = ids.get(0); }
        for (Seat s : seats(reg, defs, realm)) {
            double v = s.occupied() ? s.value - 5 : 0;
            if (!rulerId.isBlank() && !rulerId.equals(s.holderId)) try (var lease = reg.acquire(rulerId)) {
                if (lease != null) v += (CharacterStats.value(lease.get(), s.attr) - 5) * 0.5;
            }
            for (Map.Entry<String, Double> e : s.role.councilEffects.entrySet()) m.merge(e.getKey(), e.getValue() * v, Double::sum);
        }
        return m;
    }
}
