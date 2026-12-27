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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.bus.BusGroup;
import net.minecraftforge.eventbus.api.listener.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.lang.invoke.MethodHandles;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Mod(FillAxeMod.MOD_ID)
public class FillAxeMod {
    public static final String MOD_ID = "fillaxe";
    private static final String CUSTOM_TAG = "is_fill_axe";
    private static final Map<UUID, BlockPos[]> playerSelections = new HashMap<>();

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
                event.getEntity().sendSystemMessage(
                    Component.literal("§aПервая точка зафиксирована [" + formatPos(clickedPos) + "]")
                );
            } else {
                positions[1] = clickedPos;
                playerSelections.put(playerId, positions);
                event.getEntity().sendSystemMessage(
                    Component.literal("§aВторая точка зафиксирована [" + formatPos(clickedPos) + "]")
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
            .requires(source -> source.hasPermission(2))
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
                player.sendSystemMessage(Component.literal("§eВы получили специальный деревянный топор!"));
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
                            player.sendSystemMessage(Component.literal("§cСначала выделите две точки топором!"));
                            return 0;
                        }

                        ResourceLocation blockId = ResourceLocation.tryParse(blockInput);
                        if (blockId == null || !BuiltInRegistries.BLOCK.containsKey(blockId)) {
                            player.sendSystemMessage(Component.literal("§cНеизвестный блок: " + blockInput));
                            return 0;
                        }

                        Block block = BuiltInRegistries.BLOCK.getValue(blockId);
                        int filledCount = fillArea(level, positions[0], positions[1], block);

                        player.sendSystemMessage(Component.literal("§aЗаполнено блоков: " + filledCount));
                        return 1;
                    })
                )
            )
        );

        event.getDispatcher().register(Commands.literal("deletemark")
            .executes(context -> {
                if (!(context.getSource().getEntity() instanceof ServerPlayer player)) {
                    return 0;
                }
                playerSelections.remove(player.getUUID());
                player.sendSystemMessage(Component.literal("§eМетки успешно удалены."));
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

    private int fillArea(ServerLevel level, BlockPos pos1, BlockPos pos2, Block block) {
        int minX = Math.min(pos1.getX(), pos2.getX());
        int minY = Math.min(pos1.getY(), pos2.getY());
        int minZ = Math.min(pos1.getZ(), pos2.getZ());
        int maxX = Math.max(pos1.getX(), pos2.getX());
        int maxY = Math.max(pos1.getY(), pos2.getY());
        int maxZ = Math.max(pos1.getZ(), pos2.getZ());

        int count = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    level.setBlock(new BlockPos(x, y, z), block.defaultBlockState(), 3);
                    count++;
                }
            }
        }
        return count;
    }
}
