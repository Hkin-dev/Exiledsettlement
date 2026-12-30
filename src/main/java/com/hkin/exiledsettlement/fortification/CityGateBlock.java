package com.hkin.exiledsettlement.fortification;

import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.*;

/** Twelve real, paid panels form a three-wide four-high portcullis. */
public final class CityGateBlock extends Block {
    public static final DirectionProperty FACING=BlockStateProperties.HORIZONTAL_FACING;
    public static final IntegerProperty COLUMN=IntegerProperty.create("column",0,2), ROW=IntegerProperty.create("row",0,3), MODE=IntegerProperty.create("mode",0,2);
    public static final BooleanProperty OPEN=BlockStateProperties.OPEN;
    public CityGateBlock(Properties properties){super(properties);registerDefaultState(stateDefinition.any().setValue(FACING,Direction.NORTH).setValue(COLUMN,0).setValue(ROW,0).setValue(MODE,0).setValue(OPEN,true));}
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder){builder.add(FACING,COLUMN,ROW,MODE,OPEN);}
    @Override protected VoxelShape getShape(BlockState state,BlockGetter level,BlockPos pos,CollisionContext context){return state.getValue(FACING).getAxis()==Direction.Axis.Z?Block.box(0,0,6,16,16,10):Block.box(6,0,0,10,16,16);}
    @Override protected VoxelShape getCollisionShape(BlockState state,BlockGetter level,BlockPos pos,CollisionContext context){return state.getValue(OPEN)?Shapes.empty():getShape(state,level,pos,context);}
    @Override protected boolean isPathfindable(BlockState state,PathComputationType type){return type==PathComputationType.LAND && state.getValue(MODE)!=2;}
    @Override protected InteractionResult useWithoutItem(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit){
        if(level instanceof ServerLevel server && player instanceof net.minecraft.server.level.ServerPlayer actor)FortificationService.cycle(server,pos,actor);
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
    @Override protected void onPlace(BlockState state,Level level,BlockPos pos,BlockState old,boolean moved){
        if(!level.isClientSide && state.getValue(ROW)==0 && state.getValue(COLUMN)==0)level.scheduleTick(pos,this,10);
    }
    @Override protected void tick(BlockState state,ServerLevel level,BlockPos pos,RandomSource random){
        FortificationService.gateTick(level,pos);
        level.scheduleTick(pos,this,10);
    }
    @Override protected BlockState rotate(BlockState state,Rotation rotation){return state.setValue(FACING,rotation.rotate(state.getValue(FACING)));}
    @Override protected BlockState mirror(BlockState state,Mirror mirror){return state.rotate(mirror.getRotation(state.getValue(FACING)));}
}
