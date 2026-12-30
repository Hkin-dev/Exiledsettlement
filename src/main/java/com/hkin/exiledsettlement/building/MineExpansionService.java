package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.*;
import java.util.*;

/** A finite, visible excavation driven only by successful on-site mining cycles. */
public final class MineExpansionService {
    private MineExpansionService() {}
    public record Step(BlockPos local, BlockState state, BlockPos station, BlockPos secondStation, BlockPos floor) {}
    private static final List<Step> STEPS = LayeredMinePlan.steps();
    private static final Map<BlockPos,Integer> FIRST = new HashMap<>();
    private static final int[] LOWEST = new int[STEPS.size()+1];
    static { LOWEST[0]=-7; for(int i=0;i<STEPS.size();i++) {
        FIRST.putIfAbsent(STEPS.get(i).local(),i);
        LOWEST[i+1]=Math.min(LOWEST[i],STEPS.get(i).local().getY()-1);
    }}
    public static List<Step> steps() { return STEPS; }
    public static int lowestY(BuildingRecord mine) {return Math.min(mine.mineExpansion().waterproofMinY,mine.position().getY()+LOWEST[Math.clamp(mine.mineExpansion().cursor,0,STEPS.size())]);}
    /** Reuse completed landings for long vertical trips; never search surface-only waypoints underground. */
    public static BlockPos navigationWaypoint(SettlementCitizenEntity actor,BlockPos target) {
        if(!(actor.level() instanceof ServerLevel level))return target;
        var id=CitizenProjectionService.settlementId(actor);if(id==null)return target;
        var settlement=SettlementSavedData.get(level).findById(id).orElse(null);if(settlement==null)return target;
        var origin=actor.blockPosition();
        if(Math.abs(origin.getY()-target.getY())<=10)return target;
        for(var mine:settlement.buildings())if(mine.active() && enabled(mine)
                && (mine.contains(origin) || mine.contains(target))) {
            int y=origin.getY()-mine.position().getY();
            int next=target.getY()<origin.getY()?Math.floorDiv(y-1,6)*6:-Math.floorDiv(-y-1,6)*6;
            next=Math.min(-6,next);
            var at=world(mine,new BlockPos(-1,next,3));
            if(level.hasChunkAt(at) && level.getBlockState(at.below()).isFaceSturdy(level,at.below(),Direction.UP)
                    && level.noCollision(new AABB(at.getX()+.2,at.getY(),at.getZ()+.2,at.getX()+.8,at.getY()+1.95,at.getZ()+.8)))
                return at;
        }
        return target;
    }
    public static BlockPos world(BuildingRecord mine, BlockPos local) {
        return MineBlueprint.position(mine.position(),mine.facing(),local.getX(),local.getY(),local.getZ());
    }
    public static BlockState state(BuildingRecord mine, Step step) {
        return step.state().rotate(MineBlueprint.rotation(mine.facing()));
    }
    public static Step next(BuildingRecord mine) {
        return mine.mineExpansion().cursor >= 0 && mine.mineExpansion().cursor < STEPS.size() ? STEPS.get(mine.mineExpansion().cursor) : null;
    }
    public static boolean enabled(BuildingRecord mine) {
        return mine.type()==BuildingType.MINE && mine.customTemplate()==null;
    }
    public static List<BlockPos> frontStations(BuildingRecord mine) {
        Step step=next(mine); if(step==null)step=STEPS.getLast();
        return List.of(world(mine,step.station()),world(mine,step.secondStation()));
    }
    public static List<BlockPos> workPositions(BuildingRecord mine) {
        if(!enabled(mine) || mine.mineExpansion().stoppedAtStructure() || next(mine)==null)
            return MineBlueprint.workPositions(mine.position(),mine.facing());
        var result=new ArrayList<>(frontStations(mine));
        result.addAll(MineBlueprint.workPositions(mine.position(),mine.facing()));
        return result.stream().distinct().limit(10).toList();
    }
    public static boolean frontWorker(BuildingRecord mine,BlockPos target) {
        return enabled(mine) && target!=null && !MineBlueprint.workPositions(mine.position(),mine.facing()).contains(target);
    }
    /** Keep the claimed station separate from the block being built. The first
     * waterproofing cell takes precedence over this cursor's eventual cut. */
    public record Face(ConstructionOccupancy.Space space,BlockPos plug) {
        public boolean canWork(SettlementCitizenEntity actor,BlockPos station) {
            if (Math.abs(actor.getY()-station.getY())>1
                    || actor.distanceToSqr(Vec3.atBottomCenterOf(station))>=2.25
                    || space.intersects(actor.getBoundingBox())) return false;
            return plug==null || actor.onGround() && !actor.isInWater() && actor.canStandAtPosition(station)
                    && reaches(actor.getEyePosition());
        }
        private boolean reaches(Vec3 eye) {
            return plug==null || eye.distanceToSqr(Vec3.atCenterOf(plug))<=MineWaterproofingService.REACH*MineWaterproofingService.REACH;
        }
        public boolean available(ServerLevel level,SettlementCitizenEntity actor,BlockPos station) {
            if (!level.hasChunkAt(station)) return false;
            if (space.boxes().isEmpty()) return true;
            var body=ConstructionOccupancy.bodyAt(actor,station);
            return !space.intersects(body) && actor.canStandAtPosition(station) && level.noCollision(actor,body)
                    && reaches(Vec3.atBottomCenterOf(station).add(0,actor.getEyeHeight(),0))
                    && level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,body,
                        e->e!=actor && e.isAlive() && !e.isSpectator()).isEmpty();
        }
    }
    public static Face face(ServerLevel level, BuildingRecord mine, MineWaterproofingService.Plan plan) {
        var step=next(mine);
        if (plan.next()!=null) return new Face(ConstructionOccupancy.space(level,plan.next(),Blocks.COBBLESTONE.defaultBlockState()),plan.next());
        if (step!=null && !step.state().isAir()) {
            var at=world(mine,step.local());
            if (level.hasChunkAt(at) && !level.getBlockState(at).equals(state(mine,step)))
                return new Face(ConstructionOccupancy.space(level,at,state(mine,step)).reserveCell(at),null);
        }
        return new Face(new ConstructionOccupancy.Space(List.of()),null);
    }
    public static Item needed(BuildingRecord mine) {
        var step=next(mine); if(step==null || mine.mineExpansion().stoppedAtStructure() || step.state().isAir())return null;
        var part = step.state().is(Blocks.WALL_TORCH) ? Items.TORCH : step.state().getBlock().asItem();
        return PrimaryMaterials.mineStep(mine.constructionPrice(),part);
    }
    public static boolean matchesSupport(BuildingRecord mine, Item material, ItemStack stack) {
        // Sealing a water cell uses the existing dedicated payment and refund ledger.
        return stack.is(material) || mine.primaryMaterials() && mine.mineExpansion().waterproofPending.isEmpty()
                && WarehouseCrafting.plain(stack) && PrimaryMaterials.matches(material, stack.getItem());
    }
    public static Item needed(ServerLevel level,SettlementRecord settlement,BuildingRecord mine){
        var plan=MineWaterproofingService.inspect(level,settlement,mine);
        if(plan.next()!=null)return Items.COBBLESTONE;
        return plan.problem().isEmpty()?needed(mine):null;
    }
    public static boolean owns(BuildingRecord mine,BlockPos pos) {
        if(!enabled(mine))return false;
        if(mine.mineExpansion().waterproofSupports.containsKey(pos.asLong()))return true;
        Integer index=FIRST.get(MineBlueprint.local(mine.position(),mine.facing(),pos));
        return index!=null && index<=mine.mineExpansion().cursor;
    }
    public static void playerEdit(ServerLevel level,BlockPos pos) {
        boolean changed=false;
        for(var settlement:SettlementSavedData.get(level).settlements())for(var mine:settlement.buildings()) {
            if(!mine.active() || !enabled(mine))continue;
            var local=MineBlueprint.local(mine.position(),mine.facing(),pos);
            boolean nearby=FIRST.containsKey(local)||mine.mineExpansion().waterproofSupports.containsKey(pos.asLong());
            for(var d:Direction.values())nearby|=FIRST.containsKey(local.relative(d));
            if(nearby)changed|=mine.mineExpansion().playerEdits.add(pos.asLong());
        }
        if(changed)SettlementSavedData.get(level).touch();
    }
    static String locationGuard(ServerLevel level,SettlementRecord s,BuildingRecord mine,BlockPos at) {
        return locationGuard(level,s,mine,at,false);
    }
    private static String locationGuard(ServerLevel level,SettlementRecord s,BuildingRecord mine,BlockPos at,boolean falling) {
        if(!level.hasChunkAt(at) || level.isOutsideBuildHeight(at) || !level.getWorldBorder().isWithinBounds(at))return "矿道等待已加载的有效地形";
        if(!s.contains(at) || s.community().danger(at) || s.decorations().forbidden(at)
                || s.terrain().suppressed.contains(at.asLong()) || mine.mineExpansion().playerEdits.contains(at.asLong())
                || MobRecoveryService.owns(level,at)
                || (falling ? com.hkin.exiledsettlement.terrain.PlayerWorksService.protectedForMineFall(level,s,mine,at)
                        : com.hkin.exiledsettlement.terrain.PlayerWorksService.protectedForMineAdvance(s,mine,at))
                || com.hkin.exiledsettlement.road.RoadSpaceData.get(level).contains(at))return "矿道扩张遇到保护范围或玩家改动";
        for(var other:SettlementSavedData.get(level).settlements())if(other.active()) {
            if(other!=s && other.contains(at))return "矿道扩张遇到其他领地";
            for(var b:other.buildings())if(b!=mine && b.active() && b.containsColumn(at))return "矿道扩张避让其他建筑";
            for(var b:other.formalBlueprints())if(!b.cancellationQueued() && b.containsColumn(at))return "矿道扩张避让待建工程";
        }
        return "";
    }
    /**
     * Quarry rock and structural stone are different questions. Plain
     * sandstone is generated in beds below loose sand, outside vanilla's
     * BASE_STONE_OVERWORLD family. Admit the buried bed, not a free
     * standing block or its dressed variants. The normal claim, structure,
     * edit, loading, bearing, roof and fluid guards still surround this
     * test. Never turn this into a global construction-clearance tag.
     */
    private static boolean sedimentaryBed(ServerLevel l,BuildingRecord mine,BlockPos at,BlockState state){
        if(!state.is(Blocks.SANDSTONE) && !state.is(Blocks.RED_SANDSTONE))return false;
        if(at.getY()>=mine.position().getY()-1 || !l.hasChunkAt(at))return false;
        Block sand=state.is(Blocks.SANDSTONE)?Blocks.SAND:Blocks.RED_SAND;
        for(var d:Direction.values()){
            var other=at.relative(d);
            if(!l.hasChunkAt(other) || mine.mineExpansion().playerEdits.contains(other.asLong()))continue;
            var adjacent=l.getBlockState(other);
            if(adjacent.is(state.getBlock()) || adjacent.is(sand)
                    || d==Direction.DOWN && com.hkin.exiledsettlement.terrain.TerrainSurface.rock(adjacent))
                return true;
        }
        return false;
    }
    private static boolean rock(BlockState state) {
        return state.is(Blocks.DIRT)||state.is(Blocks.GRASS_BLOCK)||state.is(Blocks.COARSE_DIRT)
                ||state.is(Blocks.ROOTED_DIRT)||state.is(Blocks.CLAY)
                ||com.hkin.exiledsettlement.terrain.TerrainSurface.rock(state)
                ||state.is(net.minecraft.tags.BlockTags.COAL_ORES)||state.is(net.minecraft.tags.BlockTags.IRON_ORES)
                ||state.is(net.minecraft.tags.BlockTags.COPPER_ORES)||state.is(net.minecraft.tags.BlockTags.GOLD_ORES)
                ||state.is(net.minecraft.tags.BlockTags.REDSTONE_ORES)||state.is(net.minecraft.tags.BlockTags.LAPIS_ORES)
                ||state.is(net.minecraft.tags.BlockTags.DIAMOND_ORES)||state.is(net.minecraft.tags.BlockTags.EMERALD_ORES);
    }
    /** A span replaces the roof in one protected write. Its underside is a
     * planned opening, unlike the ends of the beam resting on vertical posts.
     * The old and new top faces and the walking floor are checked separately. */
    private static boolean spansPassage(ServerLevel level, BuildingRecord mine, Step step,
                                        BlockPos at, BlockState current, BlockState target) {
        if (!step.equals(next(mine)) || !target.is(net.minecraft.tags.BlockTags.LOGS)
                || !target.hasProperty(RotatedPillarBlock.AXIS)
                || !target.getValue(RotatedPillarBlock.AXIS).isHorizontal()
                || current.getBlock() instanceof FallingBlock || !current.isCollisionShapeFullBlock(level,at)
                || !current.isFaceSturdy(level,at,Direction.UP) || !level.getBlockState(at.below()).isAir())
            return false;
        Integer opening=FIRST.get(step.local().below());
        return opening!=null && opening<mine.mineExpansion().cursor && STEPS.get(opening).state().isAir();
    }
    public static String guard(ServerLevel level,SettlementRecord s,BuildingRecord mine,Step step) {
        var reason=siteGuard(level,s,mine,step);
        if(!reason.isEmpty())return reason;
        var floor=MineFloorLoads.carriedFloor(mine,step,MineWaterproofingService.terrain(level,s,mine));
        return floor==null?"":"须先加固上层矿道地坪："+floor.toShortString();
    }
    static String siteGuard(ServerLevel level,SettlementRecord s,BuildingRecord mine,Step step) {
        if(mine.mineExpansion().stoppedAtStructure())return mine.mineExpansion().reason;
        var at=world(mine,step.local());
        String reason=MineContact.excavation(level,at,state(mine,step));if(!reason.isEmpty())return reason;
        reason=locationGuard(level,s,mine,at);if(!reason.isEmpty())return reason;
        var original=BlueprintTemplates.create(mine.type(),mine.position(),mine.facing(),mine.templateVersion()).placementAt(at);
        var current=level.getBlockState(at);
        boolean shell=original!=null && current.equals(original.state())
                && (current.is(Blocks.COBBLESTONE) || current.is(Blocks.ANDESITE))
                ||mine.mineExpansion().waterproofSupports.containsKey(at.asLong())&&current.is(Blocks.COBBLESTONE);
        boolean completed=current.equals(state(mine,step));
        boolean isolatedWater=current.is(Blocks.WATER)&&current.getFluidState().isSource()&&state(mine,step).isAir();
        if(current.is(Blocks.LAVA))return "矿道遇到岩浆，停止扩建："+at.toShortString();
        if(level.getBlockEntity(at)!=null || current.getDestroySpeed(level,at)<0 || !current.getFluidState().isEmpty()&&!isolatedWater)return "矿道遇到容器、流动液体或不可挖方块："+at.toShortString();
        var terrain=MineWaterproofingService.terrain(level,s,mine);
        // The top cell being removed carries no load after the cut.
        // Certify the material left below it, just as we do for a tread.
        // The overhead-fall check below is independent of this test.
        boolean consolidated=MineWaterproofingService.granular(current)
                && MineWaterproofingService.footing(terrain,at.below(),at);
        if(!current.isAir() && !rock(current) && !sedimentaryBed(level,mine,at,current)
                && !consolidated && !shell && !completed && !isolatedWater)
            return "矿道保留非矿石地形与人工设施："+at.toShortString();
        for(var direction:Direction.values()) {
            var adjacent=at.relative(direction);
            if(!level.hasChunkAt(adjacent))return "矿道等待相邻区块加载";
            if(!level.getFluidState(adjacent).isEmpty())return (level.getBlockState(adjacent).is(Blocks.LAVA)?"矿道临近岩浆，停止扩建：":"矿道需先完成局部封水：")+adjacent.toShortString();
        }
        if(level.getBlockState(at.above()).getBlock() instanceof FallingBlock) {
            var next=state(mine,step);
            if(next.isAir() && level.getBlockState(at.above()).is(Blocks.GRAVEL)){
                for(var p=at.above();level.getBlockState(p).getBlock() instanceof FallingBlock;p=p.above()){
                    if(!level.getBlockState(p).is(Blocks.GRAVEL))return "矿道上方有其他松散方块："+p.toShortString();
                    String protection=locationGuard(level,s,mine,p,true);
                    if(!protection.isEmpty())return protection+"："+p.toShortString();
                    // Falling blocks expose the sides and top of the column to fluid updates.
                    for(var direction:Direction.values()){
                        if(direction==Direction.DOWN)continue;
                        var side=p.relative(direction);
                        if(!level.hasChunkAt(side))return "矿道等待相邻区块加载";
                        if(!level.getFluidState(side).isEmpty())
                            return (level.getBlockState(side).is(Blocks.LAVA)?"砂砾旁有岩浆，停止扩建：":"砂砾旁有水，暂停扩建：")+side.toShortString();
                    }
                }
            }else if(!MineWaterproofingService.granular(level.getBlockState(at.above()))
                    || !next.isCollisionShapeFullBlock(level,at) || !next.isFaceSturdy(level,at,Direction.UP)
                    || !next.getFluidState().isEmpty() || next.getBlock() instanceof FallingBlock
                    || !MineWaterproofingService.bearingNow(terrain,at.above())
                    || !(MineWaterproofingService.footing(terrain,at.below(),at)
                            || spansPassage(level,mine,step,at,current,next)))
                return "矿道上方有松散方块，暂停扩张："+at.above().toShortString();
        }
        // The approved operation carries its actual local landing/tread support.
        var floor=world(mine,step.floor());
        if(!level.hasChunkAt(floor))return "矿道地基等待区块加载："+floor.toShortString();
        if(!level.getFluidState(floor).isEmpty())return (level.getBlockState(floor).is(Blocks.LAVA)?"矿道地基下有岩浆，停止扩建：":"矿道地基有水，需先封水、补地坪：")+floor.toShortString();
        if(!MineWaterproofingService.footing(terrain,floor,at))
            return "矿道前方缺少稳固地面";
        boolean covered=false;
        for(int dy=1;dy<=12;dy++) {
            var roof=at.above(dy);
            if(!level.hasChunkAt(roof) || roof.getY()>=mine.position().getY()-1)break;
            if(level.getBlockState(roof).isFaceSturdy(level,roof,Direction.DOWN)
                    && !(level.getBlockState(roof).getBlock() instanceof FallingBlock)){covered=true;break;}
        }
        if(!covered)return "矿道上方覆盖不足";
        return "";
    }
    // A staged placement suppresses neighbour updates until protection checks commit.
    // Give gravity back to vanilla and keep this same cell out of the finished template
    // until the last actual obstruction has been removed.
    private static void finishCut(ServerLevel level,BuildingRecord mine,BlockPos at,BlockState target) {
        var h=mine.mineExpansion();
        h.work=0;h.lastAction=level.getGameTime();
        if(target.isAir() && level.getBlockState(at.above()).is(Blocks.GRAVEL)){
            level.scheduleTick(at.above(),Blocks.GRAVEL,2);
            h.reason="砂砾下落后继续清挖："+at.toShortString();
        }else{
            h.cursor++;h.reason="";
        }
        MineWaterproofingService.invalidate(mine);
        SettlementSavedData.get(level).touch();
    }
    private static boolean falling(ServerLevel level,BlockPos at){
        return !level.getEntitiesOfClass(net.minecraft.world.entity.item.FallingBlockEntity.class,
                new AABB(at).expandTowards(0,12,0),e->e.getBlockState().is(Blocks.GRAVEL)).isEmpty();
    }
    public static void animate(ServerLevel level,BuildingRecord mine,SettlementCitizenEntity actor) {
        Step step=next(mine);if(step==null)return;
        var pending=mine.mineExpansion().waterproofPending;
        var at=pending.isEmpty()?world(mine,step.local()):pending.getFirst();
        actor.getLookControl().setLookAt(at.getX()+.5,at.getY()+.5,at.getZ()+.5);
        actor.swing(InteractionHand.MAIN_HAND);
        var before=level.getBlockState(at);
        if(!before.isAir())level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK,before),at.getX()+.5,at.getY()+.5,at.getZ()+.5,3,.2,.2,.2,.02);
    }
    public static void completedCycle(ServerLevel level,SettlementSavedData data,SettlementRecord s,
            BuildingRecord mine,CitizenRecord citizen,SettlementCitizenEntity actor) {
        if(com.hkin.exiledsettlement.debug.ConstructionDebugService.workEnabled(level,s))return;
        var history=mine.mineExpansion();var step=next(mine);
        if(history.stoppedAtStructure())return;
        if(step==null){history.reason="地下扩张范围已完成，继续混合采掘";return;}
        if(!MineProductionService.open(mine)
                || citizen.profession()!=CitizenProfession.MINER || !mine.id().equals(citizen.workBuildingId())
                || CitizenWorkService.schedulePhase(level.getDayTime(),citizen)!=CitizenWorkService.SchedulePhase.WORK
                || citizen.targetPosition()==null || !frontStations(mine).contains(citizen.targetPosition()))return;
        var face=face(level,mine,MineWaterproofingService.inspect(level,s,mine));
        if(history.stoppedAtStructure() || !face.canWork(actor,citizen.targetPosition()))return;
        history.work=Math.min(2,history.work+1);data.touch();
        if(history.work<2 || level.getGameTime()-history.lastAction<com.hkin.exiledsettlement.citizen.CitizenToolSpeed.interval(citizen,200))return;
        MineWaterproofingService.invalidate(mine);
        var preparation=MineWaterproofingService.inspect(level,s,mine);
        if(!preparation.problem().isEmpty()){history.reason=preparation.problem();data.touch();return;}
        if(preparation.next()!=null){MineWaterproofingService.build(level,data,s,mine,citizen,actor);return;}
        String reason=guard(level,s,mine,step);
        if(!reason.isEmpty()){history.reason=reason;return;}
        var at=world(mine,step.local());var before=level.getBlockState(at);var target=state(mine,step);
        if(target.isAir() && falling(level,at))return;
        if(before.equals(target)){finishCut(level,mine,at,target);return;}
        Item material=needed(mine);
        int tool=CitizenEquipmentService.toolSlotForWork(citizen);

        if(face(level,mine,preparation).space().occupied(level,actor)) {history.reason="矿道支护位置有居民，稍后施工";return;}
        // Existing work cycle reserves ample free slots; real excavation loot is separate from random finds.
        try (var intent=s.construction.start(level,s,mine.id(),"mine",at,target,material,1);
             var payment=ConstructionOrder.reserve(level,s,mine.id(),citizen.id(),material,1)) {
            if(!intent.ready()){history.reason="矿场施工记录待核对";return;}
            if (!payment.ready()) {history.reason="矿道等待仓库补充台阶、支护或照明材料";return;}
            if (!TimedConstructionService.put(level,at,target,actor)) {history.reason="矿道扩张被保护事件阻止";return;}
            payment.commit();
            intent.commit();
            if(material!=null) com.hkin.exiledsettlement.blueprint.FabricatedParts.record(level,at,target,material,1);
        }
        if(!before.isAir())citizen.damageInventoryItem(tool,1);
        level.levelEvent(2001,at,Block.getId(before));
        finishCut(level,mine,at,target);
        com.hkin.exiledsettlement.debug.SaveAcceptanceService.action(level,citizen,"mine_expand",at,
                net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(target.getBlock()).toString(),1);
        data.touch();
    }
    /** Same registered excavation and safety checks, without a mining cycle or invented supplies. */
    public static boolean debugAdvance(ServerLevel level,SettlementRecord s,BuildingRecord mine) {
        if(mine.mineExpansion().stoppedAtStructure() || !com.hkin.exiledsettlement.debug.ConstructionDebugService.workEnabled(level,s)
                || !enabled(mine) || !mine.active() || mine.demolitionQueued())return false;
        var step=next(mine);if(step==null)return false;
        var history=mine.mineExpansion();MineWaterproofingService.invalidate(mine);
        var preparation=MineWaterproofingService.inspect(level,s,mine);
        if(!preparation.problem().isEmpty()){history.reason=preparation.problem();SettlementSavedData.get(level).touch();return false;}
        if(preparation.next()!=null)return MineWaterproofingService.debugAdvance(level,s,mine,preparation);
        String reason=guard(level,s,mine,step);
        if(!reason.isEmpty()){history.reason=reason;SettlementSavedData.get(level).touch();return false;}
        var at=world(mine,step.local());var target=state(mine,step);
        if(target.isAir() && falling(level,at))return false;
        if(!com.hkin.exiledsettlement.debug.ConstructionForceWork.put(level,s,at,target)) {
            history.reason="调试矿井扩建等待占位离开或保护许可";return false;
        }
        finishCut(level,mine,at,target);return true;
    }
    public static BuildingBlueprintTemplate template(BuildingRecord mine,BuildingBlueprintTemplate base) {
        var history=mine.mineExpansion();if(history.cursor==0&&history.waterproofSupports.isEmpty())return base;
        if(history.cached!=null && history.cachedCursor==history.cursor)return history.cached;
        var cells=new LinkedHashMap<BlockPos,BlueprintPlacement>();base.placements().forEach(p->cells.put(p.position(),p));
        var latest=new HashMap<BlockPos,Integer>();
        for(int i=0;i<Math.min(history.cursor,STEPS.size());i++) {
            var step=STEPS.get(i);var at=world(mine,step.local());var target=state(mine,step);
            var part=target.isAir()?null:target.getBlock().asItem();
            boolean priced=part!=null && base.constructionPrice()==PrimaryMaterials.CURRENT;
            cells.put(at,new BlueprintPlacement(at,target,priced?PrimaryMaterials.mineStep(base.constructionPrice(),part):part,
                    target.isAir()?BlueprintPlacementMode.CLEARANCE:BlueprintPlacementMode.STRUCTURE,
                    part==null?0:1,priced));
            latest.put(at,i);
        }
        history.waterproofSupports.forEach((packed,before)->{var at=BlockPos.of(packed);
            if(latest.getOrDefault(at,-1)<before)cells.put(at,new BlueprintPlacement(at,Blocks.COBBLESTONE.defaultBlockState(),Items.COBBLESTONE));
        });
        int minX=base.minCorner().getX(),maxX=base.maxCorner().getX(),minZ=base.minCorner().getZ(),maxZ=base.maxCorner().getZ();
        int minY=base.minCorner().getY(),maxY=base.maxCorner().getY();
        for(var at:cells.keySet()){minX=Math.min(minX,at.getX());maxX=Math.max(maxX,at.getX());minZ=Math.min(minZ,at.getZ());maxZ=Math.max(maxZ,at.getZ());minY=Math.min(minY,at.getY());maxY=Math.max(maxY,at.getY());}
        history.cached=base.constructionPrice()==PrimaryMaterials.CURRENT
                ? base.extendedMine(new BlockPos(minX,minY,minZ),new BlockPos(maxX,maxY,maxZ),List.copyOf(cells.values()))
                : new BuildingBlueprintTemplate(base.type(),base.anchor(),base.facing(),maxX-minX+1,maxZ-minZ+1,maxY-minY+1,
                new BlockPos(minX,minY,minZ),new BlockPos(maxX,maxY,maxZ),base.transitionMargin(),List.copyOf(cells.values()),base.entrances());
        history.cachedCursor=history.cursor;return history.cached;
    }
}
