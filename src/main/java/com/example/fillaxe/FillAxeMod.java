package com.example.fillaxe;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.bus.BusGroup;
import net.minecraftforge.eventbus.api.listener.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.lang.invoke.MethodHandles;
import java.util.*;

@Mod(FillAxeMod.MOD_ID)
public class FillAxeMod {
    public static final String MOD_ID = "fillaxe";
    private static final String CUSTOM_TAG = "is_fill_axe";
    private static final int MAX_UNDO_HISTORY = 10;

    private static final Map<UUID, BlockPos[]> playerSelections = new HashMap<>();
    private static final Map<UUID, Deque<UndoSnapshot>> undoHistory = new HashMap<>();

    // Снимок состояния блоков до заливки
    private record UndoSnapshot(ServerLevel level, Map<BlockPos, BlockState> previousBlocks) {}

    public FillAxeMod() {
        BusGroup.DEFAULT.register(MethodHandles.lookup(), this);
    }

    @SubscribeEvent
    public boolean onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (event.getLevel().isClientSide() || event.getHand() != InteractionHand.MAIN_HAND) {
            return false;
        }

        ItemStack heldItem = event.getItemStack();
        if (heldItem.is(Items.WOODEN_AXE) && hasCustomTag(heldItem)) {
            BlockPos clickedPos = event.getPos();
            UUID playerId = event.getEntity().getUUID();
            BlockPos[] positions = playerSelections.getOrDefault(playerId, new BlockPos[2]);

            if (positions[0] == null || (positions[0] != null && positions[1] != null)) {
                positions[0] = clickedPos;
                positions[1] = null;
                playerSelections.put(playerId, positions);
                event.getEntity().displayClientMessage(
                    Component.literal("§aПервая точка зафиксирована [" + formatPos(clickedPos) + "]"), false
                );
            } else {
                positions[1] = clickedPos;
                playerSelections.put(playerId, positions);
                event.getEntity().displayClientMessage(
                    Component.literal("§aВторая точка зафиксирована [" + formatPos(clickedPos) + "]"), false
                );
            }

            event.setCancellationResult(InteractionResult.SUCCESS);
            return true;
        }
        return false;
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        SuggestionProvider<CommandSourceStack> blockSuggestions = (context, builder) ->
            SharedSuggestionProvider.suggestResource(BuiltInRegistries.BLOCK.keySet(), builder);

        event.getDispatcher().register(Commands.literal("fillaxe")
            .executes(context -> {
                if (!(context.getSource().getEntity() instanceof ServerPlayer player)) {
                    return 0;
                }
                ItemStack axe = new ItemStack(Items.WOODEN_AXE);

                CompoundTag tag = new CompoundTag();
                tag.putBoolean(CUSTOM_TAG, true);
                axe.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
                axe.set(DataComponents.CUSTOM_NAME, Component.literal("§6Топор заполнения"));

                player.getInventory().add(axe);
                player.displayClientMessage(Component.literal("§eВы получили специальный деревянный топор!"), false);
                return 1;
            })
            .then(Commands.literal("fill")
                .then(Commands.argument("block", StringArgumentType.greedyString())
                    .suggests(blockSuggestions)
                    .executes(context -> {
                        if (!(context.getSource().getEntity() instanceof ServerPlayer player)) {
                            return 0;
                        }
                        ServerLevel level = context.getSource().getLevel();
                        String blockInput = StringArgumentType.getString(context, "block").trim();

                        BlockPos[] positions = playerSelections.get(player.getUUID());
                        if (positions == null || positions[0] == null || positions[1] == null) {
                            player.displayClientMessage(Component.literal("§cСначала выделите две точки топором!"), false);
                            return 0;
                        }

                        Identifier blockId = Identifier.tryParse(blockInput);
                        if (blockId == null || !BuiltInRegistries.BLOCK.containsKey(blockId)) {
                            player.displayClientMessage(Component.literal("§cНеизвестный блок: " + blockInput), false);
                            return 0;
                        }

                        Block block = BuiltInRegistries.BLOCK.getValue(blockId);
                        int filledCount = fillArea(player.getUUID(), level, positions[0], positions[1], block);

                        player.displayClientMessage(Component.literal("§aЗаполнено блоков: " + filledCount), false);
                        return 1;
                    })
                )
            )
            // Новая команда /fillaxe undo
            .then(Commands.literal("undo")
                .executes(context -> {
                    if (!(context.getSource().getEntity() instanceof ServerPlayer player)) {
                        return 0;
                    }
                    Deque<UndoSnapshot> history = undoHistory.get(player.getUUID());
                    if (history == null || history.isEmpty()) {
                        player.displayClientMessage(Component.literal("§cНет действий для отмены!"), false);
                        return 0;
                    }

                    UndoSnapshot lastAction = history.pop();
                    int restoredCount = 0;
                    for (Map.Entry<BlockPos, BlockState> entry : lastAction.previousBlocks().entrySet()) {
                        lastAction.level().setBlock(entry.getKey(), entry.getValue(), 3);
                        restoredCount++;
                    }

                    player.displayClientMessage(Component.literal("§eОтменено! Восстановлено блоков: " + restoredCount), false);
                    return 1;
                })
            )
        );

        event.getDispatcher().register(Commands.literal("deletemark")
            .executes(context -> {
                if (!(context.getSource().getEntity() instanceof ServerPlayer player)) {
                    return 0;
                }
                playerSelections.remove(player.getUUID());
                player.displayClientMessage(Component.literal("§eМетки успешно удалены."), false);
                return 1;
            })
        );
    }

    private boolean hasCustomTag(ItemStack stack) {
        CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
        if (customData == null) {
            return false;
        }
        return customData.copyTag().getBooleanOr(CUSTOM_TAG, false);
    }

    private String formatPos(BlockPos pos) {
        return pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
    }

    private int fillArea(UUID playerId, ServerLevel level, BlockPos pos1, BlockPos pos2, Block block) {
        int minX = Math.min(pos1.getX(), pos2.getX());
        int minY = Math.min(pos1.getY(), pos2.getY());
        int minZ = Math.min(pos1.getZ(), pos2.getZ());
        int maxX = Math.max(pos1.getX(), pos2.getX());
        int maxY = Math.max(pos1.getY(), pos2.getY());
        int maxZ = Math.max(pos1.getZ(), pos2.getZ());

        Map<BlockPos, BlockState> savedBlocks = new HashMap<>();
        BlockState newState = block.defaultBlockState();
        int count = 0;

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos currentPos = new BlockPos(x, y, z);
                    // Сохраняем старый блок в снимок перед заменой
                    savedBlocks.put(currentPos, level.getBlockState(currentPos));
                    level.setBlock(currentPos, newState, 3);
                    count++;
                }
            }
        }

        // Добавляем снимок в стек истории (не более 10 последних действий)
        Deque<UndoSnapshot> history = undoHistory.computeIfAbsent(playerId, k -> new ArrayDeque<>());
        if (history.size() >= MAX_UNDO_HISTORY) {
            history.removeLast();
        }
        history.push(new UndoSnapshot(level, savedBlocks));

        return count;
    }
}
