package dev.worldforge.troops;

import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.PopulationSimulation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Pure eligibility rules shared by settlement recruitment screens and server-side order validation. */
public final class RecruitmentEligibility {
    private RecruitmentEligibility() { }

    public record Result(boolean eligible, List<String> reasons) {
        public Result { reasons = List.copyOf(reasons); }
    }

    public static Result evaluate(Character candidate, TroopDefs.Unit unit, String requiredBuilding,
                                  String actualBuilding, String era, int year,
                                  RecruitmentQueue queue) {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(unit, "unit");
        Objects.requireNonNull(queue, "queue");
        List<String> reasons = new ArrayList<>();
        if (!candidate.alive) reasons.add("Кандидат погиб");
        if (!PopulationSimulation.canWork(candidate, year)) reasons.add("Кандидат не достиг рабочего возраста");
        if (PopulationSimulation.hasDuty(candidate, PopulationSimulation.Duty.SOLDIER)
                || "soldier".equals(candidate.props.get("wf_unit_kind")))
            reasons.add("Персонаж уже числится военнослужащим");
        if (queue.candidateReserved(candidate.globalId)) reasons.add("Персонаж уже зарезервирован в другой очереди");

        String profession = PopulationSimulation.profession(candidate);
        if (profession.isBlank() || !unit.eligibleProfessions().contains(profession))
            reasons.add("Профессия не подходит: " + (profession.isBlank() ? "не назначена" : profession));
        for (Map.Entry<String, Integer> skill : unit.requiredSkills().entrySet()) {
            int actual = PopulationSimulation.skillRank(candidate, skill.getKey());
            if (actual < skill.getValue())
                reasons.add("Недостаточный навык " + skill.getKey() + ": " + actual + "/" + skill.getValue());
        }
        if (!unit.eras().contains("any") && (era == null || !unit.eras().contains(era)))
            reasons.add("Подразделение недоступно в эпохе " + (era == null || era.isBlank() ? "не определена" : era));
        if (requiredBuilding == null || requiredBuilding.isBlank()
                || actualBuilding == null || !requiredBuilding.equals(actualBuilding))
            reasons.add("Неподходящее здание: требуется " + requiredBuilding);
        return new Result(reasons.isEmpty(), reasons);
    }
}
