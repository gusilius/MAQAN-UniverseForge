package dev.worldforge.people.mc;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.worldforge.mod.WorldForgeMod;
import dev.worldforge.mod.api.ActionExecutionService;
import dev.worldforge.mod.api.WorldForgeApi;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterInventory;
import dev.worldforge.people.CharacterInventoryActions;
import dev.worldforge.people.CharacterAccessService;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.network.NetworkHooks;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Real chest/barrel and command entry points for Character-owned shared containers. */
public final class CharacterInventoryEvents {
    private static final String OWNER_KEY = "worldforge_inventory_owner_global_id";
    private static final String CONTAINER_KEY = "worldforge_inventory_container_id";
    private static final String SOURCE_KEY = "worldforge_inventory_source_key";

    @SubscribeEvent
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (event.getSide() != LogicalSide.SERVER || !(event.getEntity() instanceof ServerPlayer player)) return;
        var state = event.getLevel().getBlockState(event.getPos());
        boolean chestBlock = state.getBlock() instanceof ChestBlock;
        boolean barrelBlock = state.getBlock() instanceof BarrelBlock;
        if (!chestBlock && !barrelBlock) return;

        BlockPos clickedPos = event.getPos().immutable();
        BlockPos partnerPos = null;
        BlockEntity clickedEntity = event.getLevel().getBlockEntity(clickedPos);
        BlockEntity partnerEntity = null;
        Container physical;
        BlockPos anchorPos = clickedPos;

        if (chestBlock) {
            ChestBlock chest = (ChestBlock) state.getBlock();
            physical = ChestBlock.getContainer(chest, state, event.getLevel(), clickedPos, false);
            if (physical == null) return; // Preserve vanilla's blocked-chest rule.
            if (state.getValue(ChestBlock.TYPE) != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
                partnerPos = clickedPos.relative(ChestBlock.getConnectedDirection(state)).immutable();
                partnerEntity = event.getLevel().getBlockEntity(partnerPos);
                if (!(clickedEntity instanceof Container) || !(partnerEntity instanceof Container)) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.FAIL);
                    return;
                }
                anchorPos = comparePosition(clickedPos, partnerPos) <= 0 ? clickedPos : partnerPos;
            }
        } else {
            if (!(clickedEntity instanceof Container container)) return;
            physical = container;
        }
        if (!(clickedEntity instanceof BlockEntity) || clickedEntity == null) return;

        Character actor = PeopleMod.playerCharacter(player.getUUID());
        if (actor == null) return; // Vanilla storage remains available before Genesis creates the canonical player Character.
        if (!PeopleMod.identityPartitionsReady()) {
            player.sendSystemMessage(Component.literal("Общие хранилища закрыты: не все реестры персонажей восстановлены."));
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.FAIL);
            return;
        }

        BlockEntity anchorEntity = anchorPos.equals(clickedPos) ? clickedEntity : partnerEntity;
        BlockEntity otherEntity = partnerPos == null ? null
                : (anchorEntity == clickedEntity ? partnerEntity : clickedEntity);
        CompoundTag anchorData = anchorEntity.getPersistentData();
        CompoundTag otherData = otherEntity == null ? null : otherEntity.getPersistentData();

        String ownerId = compatibleMetadata(anchorData, otherData, OWNER_KEY);
        String containerId = compatibleMetadata(anchorData, otherData, CONTAINER_KEY);
        String sourceKey = compatibleMetadata(anchorData, otherData, SOURCE_KEY);
        if (ownerId == null || containerId == null || sourceKey == null) {
            player.sendSystemMessage(Component.literal("У половин сундука противоречивые метаданные; доступ заблокирован, чтобы не потерять предметы."));
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.FAIL);
            return;
        }
        boolean anyMetadata = !ownerId.isBlank() || !containerId.isBlank() || !sourceKey.isBlank();
        boolean completeMetadata = !ownerId.isBlank() && !containerId.isBlank() && !sourceKey.isBlank();
        if (anyMetadata && !completeMetadata) {
            player.sendSystemMessage(Component.literal("У контейнера неполные метаданные владельца; доступ заблокирован до восстановления."));
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.FAIL);
            return;
        }
        if (!anyMetadata) {
            sourceKey = sourceKey(event.getLevel().dimension().location().toString(), anchorPos);
            containerId = "block_" + UUID.nameUUIDFromBytes(sourceKey.getBytes(StandardCharsets.UTF_8))
                    .toString().replace("-", "");
            if (!claim(player, actor, physical, containerId, sourceKey)) {
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.FAIL);
                return;
            }
            ownerId = actor.globalId;
        } else {
            Character owner = PeopleMod.authority().getGlobal(ownerId);
            if (owner != null && !owner.alive) {
                String heirId = String.valueOf(owner.props.getOrDefault("estate.recipient_global_id", ""));
                Character heir = PeopleMod.authority().getGlobal(heirId);
                if (heir != null && CharacterInventory.hasContainer(heir, containerId)) {
                    owner = heir;
                    ownerId = heir.globalId;
                }
            }
            if (owner == null || !CharacterInventory.hasContainer(owner, containerId)
                    || !CharacterInventory.canAccessContainer(owner, containerId, actor)) {
                player.sendSystemMessage(Component.literal("Контейнер принадлежит другому персонажу или доступ не предоставлен."));
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.FAIL);
                return;
            }
        }

        Character owner = PeopleMod.authority().getGlobal(ownerId);
        if (owner == null || !CharacterInventory.canAccessContainer(owner, containerId, actor)) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.FAIL);
            return;
        }

        try {
            // Validate the complete canonical contents before touching either physical chest half.
            CharacterInventory.containerItems(owner, containerId);
        } catch (RuntimeException corruptLedger) {
            player.sendSystemMessage(Component.literal(
                    "Хранилище заблокировано: данные предметов повреждены. Физические блоки не очищены."));
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.FAIL);
            return;
        }

        // Both halves carry the same durable owner/container/source identity. If a chunk save
        // persisted only one half, the next interaction repairs the missing half from the other.
        writeMetadata(anchorEntity, ownerId, containerId, sourceKey);
        if (otherEntity != null) writeMetadata(otherEntity, ownerId, containerId, sourceKey);
        clearPhysical(physical, clickedEntity, otherEntity);

        SimpleContainer view = new SimpleContainer(54);
        Character resolvedOwner = owner;
        String resolvedContainer = containerId;
        BlockPos menuPosition = anchorPos.immutable();
        BlockPos menuPartner = partnerPos == null ? null : partnerPos.immutable();
        NetworkHooks.openScreen(player, new SimpleMenuProvider(
                (id, playerInventory, ignored) -> new SharedCharacterContainerMenu(
                        id, playerInventory, player, resolvedOwner, resolvedContainer, menuPosition, menuPartner, view),
                Component.literal("Character Storage")));
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
    }

    private static String compatibleMetadata(CompoundTag primary, CompoundTag secondary, String key) {
        String first = primary.getString(key);
        String second = secondary == null ? "" : secondary.getString(key);
        if (!first.isBlank() && !second.isBlank() && !first.equals(second)) return null;
        return first.isBlank() ? second : first;
    }

    private static void writeMetadata(BlockEntity entity, String ownerId, String containerId, String sourceKey) {
        if (entity == null) return;
        CompoundTag data = entity.getPersistentData();
        data.putString(OWNER_KEY, ownerId);
        data.putString(CONTAINER_KEY, containerId);
        data.putString(SOURCE_KEY, sourceKey);
        entity.setChanged();
    }

    private static int comparePosition(BlockPos left, BlockPos right) {
        int x = Integer.compare(left.getX(), right.getX());
        if (x != 0) return x;
        int z = Integer.compare(left.getZ(), right.getZ());
        if (z != 0) return z;
        return Integer.compare(left.getY(), right.getY());
    }

    private static boolean claim(ServerPlayer player, Character owner, Container physical,
                                 String containerId, String sourceKey) {
        if (CharacterInventory.hasContainerImportSource(owner, containerId, sourceKey))
            return PeopleMod.persistCharacter(owner, player.getServer());
        List<CharacterInventory.Item> stacks = new ArrayList<>();
        for (int i = 0; i < physical.getContainerSize(); i++) {
            ItemStack stack = physical.getItem(i);
            if (stack.isEmpty()) continue;
            var key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (key == null) return false;
            stacks.add(new CharacterInventory.Item(key.toString(), stack.getCount(),
                    stack.save(new CompoundTag()).toString()));
        }
        String requestId = "inventory-block-claim:" + UUID.nameUUIDFromBytes(
                sourceKey.getBytes(StandardCharsets.UTF_8));
        List<String> args = List.of(containerId, sourceKey, Integer.toString(stacks.size()));
        long minute = WorldForgeApi.clock().worldMinute();
        ActionExecutionService.Request request = new ActionExecutionService.Request(
                requestId, "inventory.container.claim", "character:" + owner.globalId,
                owner.globalId, args, minute);
        ActionExecutionService.Task task = CharacterInventoryActions.executeDurable(
                WorldForgeApi.actionExecution(), request, "inventory.container.claim", owner, owner,
                args, minute, WorldForgeMod.actionExecutionFile(player.getServer()),
                () -> CharacterAccessService.mutateGlobalsIfChanged(PeopleMod.authority(),
                        List.of(owner.globalId), participants ->
                                CharacterInventory.importContainerItems(
                                        participants.get(owner.globalId), containerId, sourceKey, stacks)),
                () -> PeopleMod.persistCharacter(owner, player.getServer()),
                "Physical container imported");
        if (task.status() != ActionExecutionService.Status.SUCCEEDED
                && !CharacterInventory.hasContainerImportSource(owner, containerId, sourceKey)) {
            player.sendSystemMessage(Component.literal("Не удалось принять содержимое: " + task.message()));
            return false;
        }
        return CharacterInventory.hasContainerImportSource(owner, containerId, sourceKey)
                && PeopleMod.persistCharacter(owner, player.getServer());
    }

    private static void clearPhysical(Container physical, BlockEntity first, BlockEntity second) {
        for (int i = 0; i < physical.getContainerSize(); i++) physical.setItem(i, ItemStack.EMPTY);
        if (first != null) first.setChanged();
        if (second != null) second.setChanged();
    }

    private static String sourceKey(String dimension, BlockPos pos) {
        String seed = WorldForgeMod.worldId() + "|" + dimension + "|"
                + pos.getX() + "|" + pos.getY() + "|" + pos.getZ();
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("wfinventory")
                        .then(Commands.literal("share")
                                .then(Commands.argument("player", EntityArgument.player())
                                        .executes(context -> changeAccess(
                                                context.getSource().getPlayerOrException(),
                                                EntityArgument.getPlayer(context, "player"), true))))
                        .then(Commands.literal("unshare")
                                .then(Commands.argument("player", EntityArgument.player())
                                        .executes(context -> changeAccess(
                                                context.getSource().getPlayerOrException(),
                                                EntityArgument.getPlayer(context, "player"), false))))
                        .then(Commands.literal("npc")
                                .then(Commands.literal("give")
                                        .then(Commands.argument("target", EntityArgument.entity())
                                                .executes(context -> transferHeld(context.getSource().getPlayerOrException(),
                                                        EntityArgument.getEntity(context, "target"), 0, ""))))
                                .then(Commands.literal("equip")
                                        .then(Commands.argument("target", EntityArgument.entity())
                                                .then(Commands.argument("slot", StringArgumentType.word())
                                                        .executes(context -> transferHeld(context.getSource().getPlayerOrException(),
                                                                EntityArgument.getEntity(context, "target"), 1,
                                                                StringArgumentType.getString(context, "slot"))))))
                                .then(Commands.literal("unequip")
                                        .then(Commands.argument("target", EntityArgument.entity())
                                                .then(Commands.argument("slot", StringArgumentType.word())
                                                        .executes(context -> changeNpcEquipment(context.getSource().getPlayerOrException(),
                                                                EntityArgument.getEntity(context, "target"),
                                                                StringArgumentType.getString(context, "slot"), false)))))
                                .then(Commands.literal("list")
                                        .then(Commands.argument("target", EntityArgument.entity())
                                                .executes(context -> listNpcInventory(context.getSource().getPlayerOrException(),
                                                        EntityArgument.getEntity(context, "target")))))
                        .then(Commands.literal("take")
                                .then(Commands.argument("target", EntityArgument.entity())
                                        .then(Commands.argument("item", StringArgumentType.word())
                                                .then(Commands.argument("amount", IntegerArgumentType.integer(1,64))
                                                        .executes(context -> takeNpcItem(context.getSource().getPlayerOrException(),
                                                                EntityArgument.getEntity(context,"target"),
                                                                StringArgumentType.getString(context,"item"),
                                                                IntegerArgumentType.getInteger(context,"amount")))))))
                        .then(Commands.literal("wear")
                                .then(Commands.argument("target", EntityArgument.entity())
                                        .then(Commands.argument("slot", StringArgumentType.word())
                                                .then(Commands.argument("item", StringArgumentType.word())
                                                        .executes(context -> wearNpcItem(context.getSource().getPlayerOrException(),
                                                                EntityArgument.getEntity(context,"target"),
                                                                StringArgumentType.getString(context,"slot"),
                                                                StringArgumentType.getString(context,"item"))))))));
    }

    private static String npcCharacterId(Entity target) {
        for (String method : List.of("globalCharacterId", "characterId", "syncedCharacterId")) {
            try {
                Object value = target.getClass().getMethod(method).invoke(target);
                if (value instanceof String id && !id.isBlank()) return id;
            } catch (ReflectiveOperationException ignored) { }
        }
        return "";
    }

    private static String npcOwner(Entity target, String method) {
        try {
            Object value = target.getClass().getMethod(method).invoke(target);
            return value instanceof String id ? id : "";
        } catch (ReflectiveOperationException ignored) { return ""; }
    }

    private static Character authorizedNpcCharacter(ServerPlayer player, Entity target) {
        if (target == null || !target.isAlive() || target.level() != player.level()) return null;
        String actor = player.getUUID().toString();
        boolean operator = player.hasPermissions(2);
        String owner = npcOwner(target, "ownerId");
        String controller = npcOwner(target, "controllerId");
        if (!operator && !actor.equals(owner) && !actor.equals(controller)) {
            player.sendSystemMessage(Component.literal("У вас нет права управлять инвентарём этого NPC."));
            return null;
        }
        String globalId = npcCharacterId(target);
        Character person = globalId.isBlank() ? null : PeopleMod.authority().getGlobal(globalId);
        if (person == null || !person.alive) {
            player.sendSystemMessage(Component.literal("Канонический персонаж NPC не найден или недоступен."));
            return null;
        }
        return person;
    }

    /** Transfer the exact held item into the NPC's canonical Character inventory, not its transient entity slots. */
    private static int transferHeld(ServerPlayer player, Entity target, int equip, String slot) {
        Character npc = authorizedNpcCharacter(player, target);
        if (npc == null) return 0;
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty()) {
            player.sendSystemMessage(Component.literal("Возьмите предмет в основную руку."));
            return 0;
        }
        if (equip == 1 && !List.of("mainhand", "offhand", "head", "chest", "legs", "feet").contains(slot)) {
            player.sendSystemMessage(Component.literal("Слот: mainhand, offhand, head, chest, legs или feet."));
            return 0;
        }
        Character actor = PeopleMod.playerCharacter(player.getUUID());
        if (actor == null || !PlayerInventoryBridge.syncNow(player)) {
            player.sendSystemMessage(Component.literal("Не удалось синхронизировать ваш Character-инвентарь; предмет не передан."));
            return 0;
        }
        String itemId = BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
        int amount = equip == 1 ? 1 : held.getCount();
        if (!CharacterInventory.transferByGlobalId(PeopleMod.authority(), actor.globalId, npc.globalId, itemId, amount)) {
            player.sendSystemMessage(Component.literal("Передача отклонена: предмет не найден в каноническом инвентаре или персонаж занят другой операцией."));
            return 0;
        }
        Character currentNpc = PeopleMod.authority().getGlobal(npc.globalId);
        if (equip == 1 && !CharacterInventory.equip(currentNpc, slot, itemId)) {
            PeopleMod.persistCharacter(currentNpc, player.getServer());
            PlayerInventoryBridge.projectNow(player);
            player.sendSystemMessage(Component.literal("Предмет передан в инвентарь NPC, но не удалось надеть его; предмет сохранён в инвентаре NPC."));
            return 0;
        }
        boolean targetSaved = PeopleMod.persistCharacter(currentNpc, player.getServer());
        boolean playerProjected = PlayerInventoryBridge.projectNow(player);
        if (!targetSaved || !playerProjected) {
            player.sendSystemMessage(Component.literal("Передача применена, но сохранение одной из сторон не подтверждено. Предметы оставлены в канонических реестрах; проверьте инвентари."));
            return 0;
        }
        refreshNpcEquipment(target);
        player.sendSystemMessage(Component.literal(equip == 1
                ? "Предмет передан и экипирован: " + slot
                : "Передано NPC: " + held.getHoverName().getString() + " ×" + amount));
        return 1;
    }

    private static int changeNpcEquipment(ServerPlayer player, Entity target, String slot, boolean equip) {
        Character npc = authorizedNpcCharacter(player, target);
        if (npc == null) return 0;
        if (!List.of("mainhand", "offhand", "head", "chest", "legs", "feet").contains(slot)) {
            player.sendSystemMessage(Component.literal("Неизвестный слот экипировки."));
            return 0;
        }
        boolean changed = equip ? false : CharacterInventory.unequip(npc, slot);
        if (!changed || !PeopleMod.persistCharacter(npc, player.getServer())) {
            player.sendSystemMessage(Component.literal("Слот пуст или изменение не удалось сохранить."));
            return 0;
        }
        refreshNpcEquipment(target);
        player.sendSystemMessage(Component.literal("Предмет снят со слота " + slot + " и помещён в личный инвентарь NPC."));
        return 1;
    }


    private static int takeNpcItem(ServerPlayer player,Entity target,String itemId,int amount) {
        Character npc=authorizedNpcCharacter(player,target);
        Character actor=PeopleMod.playerCharacter(player.getUUID());
        if(npc==null||actor==null||!PlayerInventoryBridge.syncNow(player))return 0;
        if(!CharacterInventory.transferByGlobalId(PeopleMod.authority(),npc.globalId,actor.globalId,itemId,amount)){
            player.sendSystemMessage(Component.literal("У NPC нет такого количества предметов."));
            return 0;
        }
        Character updatedNpc=PeopleMod.authority().getGlobal(npc.globalId);
        boolean saved=PeopleMod.persistCharacter(updatedNpc,player.getServer());
        boolean projected=PlayerInventoryBridge.projectNow(player);
        if(!saved||!projected){
            player.sendSystemMessage(Component.literal("Передача применена, но сохранение не подтверждено; проверьте оба инвентаря."));
            return 0;
        }
        refreshNpcEquipment(target);
        player.sendSystemMessage(Component.literal("Получено из инвентаря NPC: "+itemId+" ×"+amount));
        return 1;
    }

    private static int wearNpcItem(ServerPlayer player,Entity target,String slot,String itemId) {
        Character npc=authorizedNpcCharacter(player,target);
        if(npc==null)return 0;
        if(!List.of("mainhand","offhand","head","chest","legs","feet").contains(slot)
                ||!CharacterInventory.equip(npc,slot,itemId)){
            player.sendSystemMessage(Component.literal("Не удалось экипировать предмет: проверьте слот и наличие предмета в инвентаре NPC."));
            return 0;
        }
        if(!PeopleMod.persistCharacter(npc,player.getServer())){
            player.sendSystemMessage(Component.literal("Экипировка изменена в памяти, но сохранение не подтверждено."));
            return 0;
        }
        refreshNpcEquipment(target);
        player.sendSystemMessage(Component.literal("NPC экипирован: "+itemId+" → "+slot));
        return 1;
    }


    private static int takeNpcItem(ServerPlayer player,Entity target,String itemId,int amount) {
        Character npc=authorizedNpcCharacter(player,target);
        Character actor=PeopleMod.playerCharacter(player.getUUID());
        if(npc==null||actor==null||!PlayerInventoryBridge.syncNow(player))return 0;
        if(!CharacterInventory.transferByGlobalId(PeopleMod.authority(),npc.globalId,actor.globalId,itemId,amount)){
            player.sendSystemMessage(Component.literal("У NPC нет такого количества предметов."));
            return 0;
        }
        Character updatedNpc=PeopleMod.authority().getGlobal(npc.globalId);
        boolean saved=PeopleMod.persistCharacter(updatedNpc,player.getServer());
        boolean projected=PlayerInventoryBridge.projectNow(player);
        if(!saved||!projected){
            player.sendSystemMessage(Component.literal("Передача применена, но сохранение не подтверждено; проверьте оба инвентаря."));
            return 0;
        }
        refreshNpcEquipment(target);
        player.sendSystemMessage(Component.literal("Получено из инвентаря NPC: "+itemId+" ×"+amount));
        return 1;
    }

    private static int wearNpcItem(ServerPlayer player,Entity target,String slot,String itemId) {
        Character npc=authorizedNpcCharacter(player,target);
        if(npc==null)return 0;
        if(!List.of("mainhand","offhand","head","chest","legs","feet").contains(slot)
                ||!CharacterInventory.equip(npc,slot,itemId)){
            player.sendSystemMessage(Component.literal("Не удалось экипировать предмет: проверьте слот и наличие предмета в инвентаре NPC."));
            return 0;
        }
        if(!PeopleMod.persistCharacter(npc,player.getServer())){
            player.sendSystemMessage(Component.literal("Экипировка изменена в памяти, но сохранение не подтверждено."));
            return 0;
        }
        refreshNpcEquipment(target);
        player.sendSystemMessage(Component.literal("NPC экипирован: "+itemId+" → "+slot));
        return 1;
    }

    private static int listNpcInventory(ServerPlayer player, Entity target) {
        Character npc = authorizedNpcCharacter(player, target);
        if (npc == null) return 0;
        player.sendSystemMessage(Component.literal("Инвентарь NPC:"));
        for (CharacterInventory.Item item : CharacterInventory.items(npc))
            player.sendSystemMessage(Component.literal(" • " + item.id() + " ×" + item.count()));
        for (var entry : CharacterInventory.equipment(npc).entrySet())
            player.sendSystemMessage(Component.literal(" • " + entry.getKey() + ": " + entry.getValue().id()));
        return 1;
    }

    private static void refreshNpcEquipment(Entity target) {
        if (target instanceof WFNpc npc) {
            npc.refreshEquipmentFromLedger();
            return;
        }
        try {
            target.getClass().getMethod("refreshName").invoke(target);
        } catch (ReflectiveOperationException ignored) { }
    }

    private static int changeAccess(ServerPlayer player, ServerPlayer target, boolean grant) {
        if (!(player.containerMenu instanceof SharedCharacterContainerMenu menu)) {
            player.sendSystemMessage(Component.literal("Сначала откройте управляемый общий контейнер."));
            return 0;
        }
        Character owner = PeopleMod.authority().getGlobal(menu.ownerGlobalId());
        Character actor = PeopleMod.playerCharacter(player.getUUID());
        Character grantee = PeopleMod.playerCharacter(target.getUUID());
        if (owner == null || actor == null || grantee == null || !owner.globalId.equals(actor.globalId)) {
            player.sendSystemMessage(Component.literal("Доступ может менять только персонаж-владелец; оба аккаунта должны иметь Genesis-персонажа."));
            return 0;
        }
        String actionId = grant ? "inventory.container.grant_access" : "inventory.container.revoke_access";
        List<String> args = List.of(menu.containerId(), grantee.globalId);
        long minute = WorldForgeApi.clock().worldMinute();
        ActionExecutionService.Request request = new ActionExecutionService.Request(
                "inventory-access:" + UUID.randomUUID(), actionId, "character:" + actor.globalId,
                owner.globalId, args, minute);
        ActionExecutionService.Task task = CharacterInventoryActions.executeDurable(
                WorldForgeApi.actionExecution(), request, actionId, owner, actor, args, minute,
                WorldForgeMod.actionExecutionFile(player.getServer()),
                () -> CharacterAccessService.mutateGlobalsIfChanged(PeopleMod.authority(),
                        List.of(owner.globalId), participants -> grant
                                ? CharacterInventory.grantContainerAccess(
                                        participants.get(owner.globalId), menu.containerId(), grantee.globalId)
                                : CharacterInventory.revokeContainerAccess(
                                        participants.get(owner.globalId), menu.containerId(), grantee.globalId)),
                () -> PeopleMod.persistCharacter(owner, player.getServer()),
                grant ? "Access granted" : "Access revoked");
        if (task.status() != ActionExecutionService.Status.SUCCEEDED) {
            player.sendSystemMessage(Component.literal("Не удалось изменить доступ: " + task.message()));
            return 0;
        }
        player.sendSystemMessage(Component.literal(grant ? "Доступ предоставлен." : "Доступ отозван."));
        return 1;
    }
}
