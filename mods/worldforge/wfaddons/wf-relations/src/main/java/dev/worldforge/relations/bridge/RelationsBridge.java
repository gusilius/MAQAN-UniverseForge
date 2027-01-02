package dev.worldforge.relations.bridge;

import dev.worldforge.dialogue.Ctx;
import dev.worldforge.dialogue.DialogueApi;
import dev.worldforge.mod.TitleData;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterAccessService;
import dev.worldforge.people.bridge.DialogueBridge;
import dev.worldforge.relations.Relations;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Dialogue conditions and effects backed by scoped canonical Character leases.
 */
public final class RelationsBridge {
    private RelationsBridge() { }

    private static void extend(Ctx ctx, Character npc, String playerId, TitleData data) {
        Relations.Bond bond = relations.bond(playerId, npc.id);
        ctx.var("hearts", bond.heartsText()).var("mood", bond.mood())
                .var("affinity", String.valueOf(bond.affinity)).var("love", String.valueOf(bond.love))
                .var("reply", "");
        Relations.Request request = relations.openRequest(npc.id);
        ctx.var("request", request == null ? "" : request.text);
        String playerRealm = playerId == null ? "" : relations.hooks.realmOf(playerId);
        List<String> neighbors = playerRealm.isEmpty() ? List.of() : relations.hooks.neighbors(playerRealm);
        for (int i = 0; i < 3; i++) {
            TitleData.Realm neighbor = i < neighbors.size() ? data.realms.get(neighbors.get(i)) : null;
            ctx.var("neighbor" + (i + 1), neighbor == null ? "" : neighbor.id)
                    .var("neighbor" + (i + 1) + "_name", neighbor == null ? "" : neighbor.name);
        }
    }

    public static Relations relations = new Relations();
    public static Function<String, CharacterAccessService.Lease> npcs = id -> null;
    public static java.util.function.IntSupplier today = () -> 0;
    public static Random rng = new Random();

    private static String npcId(Ctx context) { return context.vars.getOrDefault("npc_id", ""); }
    private static String playerId(Ctx context) { return context.vars.getOrDefault("player_id", ""); }
    private static int number(Object value) {
        return value instanceof Number n ? n.intValue()
                : value == null ? 0 : Integer.parseInt(String.valueOf(value).trim());
    }

    private static boolean withNpcCondition(Ctx context, Predicate<Character> condition) {
        String id = npcId(context);
        if (id == null || id.isBlank()) return false;
        try (CharacterAccessService.Lease lease = npcs.apply(id)) {
            return lease != null && condition.test(lease.get());
        }
    }

    private static void withNpc(Ctx context, Consumer<Character> action) {
        String id = npcId(context);
        if (id == null || id.isBlank()) return;
        try (CharacterAccessService.Lease lease = npcs.apply(id)) {
            if (lease != null) action.accept(lease.get());
        }
    }

    private static void refresh(Ctx context, Character npc) {
        Relations.Bond bond = relations.bond(playerId(context), npc.id);
        context.var("hearts", bond.heartsText()).var("mood", bond.mood())
                .var("affinity", String.valueOf(bond.affinity)).var("love", String.valueOf(bond.love));
        Relations.Request request = relations.openRequest(npc.id);
        context.var("request", request == null ? "" : request.text);
    }

    public static void register() {
        DialogueBridge.EXTENDERS.add(RelationsBridge::extend);

        DialogueApi.registerCondition("npc_aff_at_least",
                (c, a) -> withNpcCondition(c, n -> relations.bond(playerId(c), n.id).affinity >= number(a.get("value"))));
        DialogueApi.registerCondition("npc_love_at_least",
                (c, a) -> withNpcCondition(c, n -> relations.bond(playerId(c), n.id).love >= number(a.get("value"))));
        DialogueApi.registerCondition("npc_ready",
                (c, a) -> withNpcCondition(c, n -> relations.ready(playerId(c), n, String.valueOf(a.get("kind")), today.getAsInt())));
        DialogueApi.registerCondition("npc_dating",
                (c, a) -> withNpcCondition(c, n -> relations.bond(playerId(c), n.id).dating));
        DialogueApi.registerCondition("npc_married_to_you",
                (c, a) -> withNpcCondition(c, n -> relations.bond(playerId(c), n.id).married));
        DialogueApi.registerCondition("npc_can_date",
                (c, a) -> withNpcCondition(c, n -> relations.canDate(playerId(c), n) == null));
        DialogueApi.registerCondition("npc_can_marry",
                (c, a) -> withNpcCondition(c, n -> relations.canMarry(playerId(c), n) == null));
        DialogueApi.registerCondition("npc_can_hire",
                (c, a) -> withNpcCondition(c, n -> relations.canHire(playerId(c), n) == null));
        DialogueApi.registerCondition("npc_employed_by_you",
                (c, a) -> withNpcCondition(c, n -> relations.bond(playerId(c), n.id).employed));
        DialogueApi.registerCondition("npc_has_request",
                (c, a) -> withNpcCondition(c, n -> relations.openRequest(n.id) != null));
        DialogueApi.registerCondition("npc_request_ready",
                (c, a) -> withNpcCondition(c, n -> relations.requestReady(playerId(c), n.id, today.getAsInt())));
        DialogueApi.registerCondition("player_has_realm", (c, a) -> !relations.hooks.realmOf(playerId(c)).isEmpty());
        DialogueApi.registerCondition("npc_realm_is_yours", (c, a) -> {
            String realm = relations.hooks.realmOf(playerId(c));
            return !realm.isEmpty() && realm.equals(c.vars.get("npc_realm_id"));
        });

        DialogueApi.registerEffect("npc_refresh", (c, a) -> withNpc(c, n -> refresh(c, n)));
        DialogueApi.registerEffect("npc_interact", (c, a) -> withNpc(c, n -> {
            Relations.Result result = relations.interact(playerId(c), n, String.valueOf(a.get("kind")), today.getAsInt(), rng);
            c.var("reply", result.line).var("delta", (result.delta > 0 ? "+" : "") + result.delta);
            refresh(c, n);
        }));
        DialogueApi.registerEffect("npc_gift", (c, a) -> withNpc(c, n -> {
            int value = a.get("value") != null ? number(a.get("value")) : relations.hooks.takeGift(playerId(c));
            Relations.Result result = relations.gift(playerId(c), n, value, today.getAsInt());
            c.var("reply", result.line).var("delta", (result.delta > 0 ? "+" : "") + result.delta);
            refresh(c, n);
        }));
        DialogueApi.registerEffect("npc_date", (c, a) -> withNpc(c, n -> {
            String reason = relations.canDate(playerId(c), n);
            if (reason == null) relations.startDating(playerId(c), n);
            c.var("reply", reason == null ? "Я согласен(на). Давайте узнаем друг друга лучше." : reason);
            refresh(c, n);
        }));
        DialogueApi.registerEffect("npc_marry", (c, a) -> withNpc(c, n -> {
            String reason = relations.canMarry(playerId(c), n);
            boolean success = reason == null && relations.marry(playerId(c), n, today.getAsInt());
            if (success) c.flags.add("wf_married");
            c.var("reply", success ? "Да! Тысячу раз да. Пусть весь край знает." : reason);
            refresh(c, n);
        }));
        DialogueApi.registerEffect("npc_divorce", (c, a) -> withNpc(c, n -> {
            relations.divorce(playerId(c), n);
            c.flags.remove("wf_married");
            refresh(c, n);
        }));
        DialogueApi.registerEffect("npc_hire", (c, a) -> withNpc(c, n -> {
            String reason = relations.canHire(playerId(c), n);
            boolean success = reason == null && relations.hire(playerId(c), n, today.getAsInt());
            c.var("reply", success ? "Я с вами. Жалованье - " + relations.bond(playerId(c), n.id).wage
                    + " монет в неделю." : reason);
            refresh(c, n);
        }));
        DialogueApi.registerEffect("npc_dismiss", (c, a) -> withNpc(c, n -> {
            relations.dismiss(playerId(c), n);
            refresh(c, n);
        }));
        DialogueApi.registerEffect("npc_request_offer", (c, a) -> withNpc(c, n -> {
            relations.offerRequest(n, today.getAsInt(), rng);
            refresh(c, n);
        }));
        DialogueApi.registerEffect("npc_request_complete", (c, a) -> withNpc(c, n -> {
            Relations.Result result = relations.completeRequest(playerId(c), n, today.getAsInt());
            c.var("reply", result.line);
            refresh(c, n);
        }));
        DialogueApi.registerEffect("npc_rumor", (c, a) -> withNpc(c, n -> c.var("reply", relations.rumor(n, rng))));

        // Council delegation does not use an NPC target and therefore needs no Character lease.
        DialogueApi.registerEffect("delegate", (c, a) -> {
            String realm = relations.hooks.realmOf(playerId(c));
            if (realm.isEmpty()) {
                c.var("reply", "Вы не правите государством, и мне некому служить.");
                return;
            }
            List<String> args = new ArrayList<>();
            if (a.get("args") != null) {
                for (String value : String.valueOf(a.get("args")).split("\\|"))
                    args.add(value.replace("{realm_id}", realm).trim());
            }
            String message = relations.hooks.run(playerId(c), String.valueOf(a.get("action")), realm, args);
            String successText = a.get("ok") == null ? "Будет исполнено." : String.valueOf(a.get("ok"));
            c.var("reply", message != null ? successText + " " + message : "Не получилось: " + relations.lastError);
        });
    }
}
