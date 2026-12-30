package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.blueprint.TimedConstructionService;
import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.*;
import java.util.*;

/** Bounded preparation at the current mine face. No world writes during survey or supply trips. */
public final class MineWaterproofingService {
    private MineWaterproofingService(){}
    public static final int MAX_CELLS=24, FOUNDATION_DEPTH=4;
    public static final double REACH=4.5;
    public record Plan(List<BlockPos> cells,String problem,boolean reinforcement) {
        public Plan(List<BlockPos> cells,String problem) {this(cells,problem,false);}
        public Plan {cells=List.copyOf(cells);}
        public BlockPos next(){return cells.isEmpty()?null:cells.getFirst();}
    }
    /** Also used by independent geometry checks; runtime reads stay authoritative. */
    public interface Survey {
        boolean loaded(BlockPos at);
        BlockState state(BlockPos at);
        boolean sturdy(BlockPos at,Direction face);
        boolean station(BlockPos at);
        String protection(BlockPos at);
    }
    private static Plan blocked(String reason,BlockPos at){return new Plan(List.of(),reason+"："+at.toShortString());}
    private static boolean lava(BlockState s){return s.is(Blocks.LAVA);}
    private static boolean stillWater(BlockState s){return s.is(Blocks.WATER)&&s.getFluidState().isSource();}
    private static boolean stable(Survey s,BlockPos at,Direction face){
        if(!s.loaded(at))return false;var state=s.state(at);
        return state.getFluidState().isEmpty()&&!(state.getBlock() instanceof FallingBlock)&&s.sturdy(at,face);
    }
    /** Walking on level ground and hanging a side plug are different
     * loads. Only a dry vertical stack of natural sand/gravel over verified
     * solid ground can carry the former. Never anchor a plug to loose fill,
     * rely on a cell we are about to remove, or treat an anvil as soil. */
    public static boolean granular(BlockState state) {
        return state.is(Blocks.SAND) || state.is(Blocks.RED_SAND) || state.is(Blocks.GRAVEL);
    }
    static boolean bearingNow(Survey s,BlockPos floor){return footing(s,floor,null);}
    public static boolean footing(Survey s,BlockPos floor,BlockPos cut) {
        if(floor.equals(cut))return false;
        if(stable(s,floor,Direction.UP))return true;
        for(int depth=0;depth<=FOUNDATION_DEPTH;depth++){
            var at=floor.below(depth);
            if(at.equals(cut) || !s.loaded(at))return false;
            var state=s.state(at);
            if(!state.getFluidState().isEmpty() || state.hasBlockEntity() || !s.sturdy(at,Direction.UP))return false;
            if(!(state.getBlock() instanceof FallingBlock))
                return depth>0 && s.sturdy(at,Direction.DOWN);
            if(!granular(state))return false;
            if(!s.sturdy(at,Direction.DOWN))return false;
        }
        return false;
    }
    private static boolean reachable(BlockPos at,List<BlockPos> stations,Survey s){
        return stations.stream().anyMatch(p->s.loaded(p)&&s.station(p)
                && new Vec3(p.getX()+.5,p.getY()+1.5,p.getZ()+.5).distanceToSqr(Vec3.atCenterOf(at))<=REACH*REACH);
    }
    public static Plan survey(BlockPos target,BlockPos floor,List<BlockPos> stations,Survey s){
        var cells=new LinkedHashSet<BlockPos>();
        var inspect=new LinkedHashSet<BlockPos>();inspect.add(target);inspect.add(floor);
        for(var d:Direction.values())inspect.add(target.relative(d));
        for(var at:inspect){
            if(!s.loaded(at))return blocked("矿道封水等待区块加载",at);
            var state=s.state(at);
            if(lava(state))return blocked("矿道遇到岩浆，停止扩建",at);
            if(!state.getFluidState().isEmpty()&&!stillWater(state))return blocked("矿道遇到流动水或含水设施，无法安全封水",at);
        }
        String targetProtection=s.protection(target);
        if(!targetProtection.isEmpty())return blocked(targetProtection,target);
        // A floor needs a continuous supported column. Never bridge an unbounded flooded cavern.
        if(!footing(s,floor,target)){
            var at=floor;boolean anchored=false;
            for(int depth=0;depth<FOUNDATION_DEPTH;depth++,at=at.below()){
                if(!s.loaded(at))return blocked("矿道地坪等待区块加载",at);
                var state=s.state(at);
                if(lava(state))return blocked("矿道地基下有岩浆，停止扩建",at);
                if(!state.isAir()&&!stillWater(state))return blocked("矿道地基不能形成可靠承重",at);
                cells.add(at.immutable());
                if(stable(s,at.below(),Direction.UP)){anchored=true;break;}
            }
            if(!anchored)return blocked("矿道地基下缺少可安全补筑的承重层",floor);
        }
        // Only seal sources immediately bordering the next excavated cell. Do not drain the water body.
        for(var d:Direction.values()){
            var at=target.relative(d);if(stillWater(s.state(at)))cells.add(at);
        }
        if(cells.isEmpty())return new Plan(List.of(),"");
        if(cells.size()>MAX_CELLS)return blocked("局部封水范围过大，需另行处理",target);
        for(var at:cells){
            String protection=s.protection(at);if(!protection.isEmpty())return blocked(protection,at);
            if(!reachable(at,stations,s))return blocked("矿道封水位置无法从稳固站位安全够到",at);
            for(var d:Direction.values()){
                var neighbour=at.relative(d);if(!s.loaded(neighbour))return blocked("矿道封水边界等待区块加载",neighbour);
                if(lava(s.state(neighbour)))return blocked("封水边界临近岩浆，停止扩建",neighbour);
            }
        }
        // Every plug must touch existing stable terrain or an earlier plug. Nothing is placed unsupported.
        var pending=new LinkedHashSet<>(cells);var ordered=new ArrayList<BlockPos>();var done=new HashSet<BlockPos>();
        while(!pending.isEmpty()){
            boolean progressed=false;
            for(var at:List.copyOf(pending)){
                boolean attached=false;
                if(at.getX()==floor.getX()&&at.getZ()==floor.getZ()&&at.getY()<=floor.getY())
                    attached=done.contains(at.below())||stable(s,at.below(),Direction.UP);
                else for(var d:Direction.values())if(done.contains(at.relative(d))||stable(s,at.relative(d),d.getOpposite())){attached=true;break;}
                if(attached){pending.remove(at);ordered.add(at);done.add(at);progressed=true;}
            }
            if(!progressed)return blocked("地下水边界无法形成连续可靠封闭面",pending.iterator().next());
        }
        return new Plan(ordered,"");
    }
    static Survey terrain(ServerLevel level,SettlementRecord s,BuildingRecord mine) {
        return new Survey(){
            public boolean loaded(BlockPos p){return level.hasChunkAt(p)&&!level.isOutsideBuildHeight(p)&&level.getWorldBorder().isWithinBounds(p);}
            public BlockState state(BlockPos p){return level.getBlockState(p);}
            public boolean sturdy(BlockPos p,Direction d){return level.getBlockState(p).isFaceSturdy(level,p,d);}
            public boolean station(BlockPos p){
                if(!loaded(p)||!loaded(p.above())||!loaded(p.below()))return false;
                var support=state(p.below());return support.getFluidState().isEmpty()
                    && (!(support.getBlock() instanceof FallingBlock) || bearingNow(this,p.below()))
                        && !support.getCollisionShape(level,p.below()).isEmpty()
                        && level.getFluidState(p).isEmpty()&&level.getFluidState(p.above()).isEmpty()
                        && level.noCollision(new AABB(p.getX()+.2,p.getY(),p.getZ()+.2,p.getX()+.8,p.getY()+1.95,p.getZ()+.8));
            }
            public String protection(BlockPos p){
                if(level.getBlockEntity(p)!=null)return "封水地坪保留容器与设施";
                return MineExpansionService.locationGuard(level,s,mine,p);
            }
        };
    }
    /**
     * Strengthen only the floor whose bearing column is (or will be) mined.
     * This is a normal paid, attached support. Water sealing and any missing
     * bed under the current heading have already been handled by survey().
     */
    private static Plan protectPassage(ServerLevel level, SettlementRecord town, BuildingRecord mine,
                                       MineExpansionService.Step step, Survey ground) {
        var floor=MineFloorLoads.reinforcement(mine,step,ground);
        if(floor==null)return new Plan(List.of(),"");
        String reason=MineExpansionService.siteGuard(level,town,mine,step);
        if(!reason.isEmpty())return new Plan(List.of(),reason);
        String protection=ground.protection(floor);
        if(!protection.isEmpty())return blocked(protection,floor);
        if(!bearingNow(ground,floor) || ground.state(floor).hasBlockEntity())
            return blocked("上层矿道地坪的承重无法确认",floor);
        if(!reachable(floor,MineExpansionService.frontStations(mine),ground))
            return blocked("从当前工位无法安全加固矿道地坪",floor);
        boolean attached=false;
        for(var direction:Direction.values()){
            var side=floor.relative(direction);
            if(!ground.loaded(side))return blocked("矿道地坪等待相邻区块加载",side);
            if(!ground.state(side).getFluidState().isEmpty())
                return blocked("矿道地坪边缘有液体，暂停加固",side);
            if(direction.getAxis().isHorizontal() && MineFloorLoads.permanentSide(mine,side)
                    && stable(ground,side,direction.getOpposite()))attached=true;
        }
        if(!attached)return blocked("矿道地坪缺少可承托的侧壁",floor);
        return new Plan(List.of(floor),"",true);
    }
    private record Cached(long tick,int cursor,Plan plan){}
    private static final Map<MineExpansionState,Cached> CACHE=new WeakHashMap<>();
    public static Plan inspect(ServerLevel level,SettlementRecord s,BuildingRecord mine){
        var h=mine.mineExpansion();var old=CACHE.get(h);
        if(h.stoppedAtStructure())return new Plan(List.of(),h.reason);
        if(old!=null&&old.tick()==level.getGameTime()&&old.cursor()==h.cursor)return old.plan();
        var step=MineExpansionService.next(mine);if(step==null||!MineExpansionService.enabled(mine))return new Plan(List.of(),"");
        var at=MineExpansionService.world(mine,step.local());
        String contact=MineContact.excavation(level,at,MineExpansionService.state(mine,step));
        var ground=terrain(level,s,mine);
        var plan=contact.isEmpty()
                ? survey(at,MineExpansionService.world(mine,step.floor()),MineExpansionService.frontStations(mine),ground)
                : new Plan(List.of(),contact);
        if(plan.next()==null && plan.problem().isEmpty())plan=protectPassage(level,s,mine,step,ground);
        if(plan.next()!=null)contact=MineContact.at(level,plan.next());
        if(!contact.isEmpty()){
            h.stopAtStructure(contact);
            SettlementSavedData.get(level).touch();
            return new Plan(List.of(),contact);
        }
        if(h.waterproofForCursor!=h.cursor||!h.waterproofPending.equals(plan.cells())){
            h.waterproofForCursor=h.cursor;h.waterproofPending=plan.cells();SettlementSavedData.get(level).touch();
        }
        CACHE.put(h,new Cached(level.getGameTime(),h.cursor,plan));return plan;
    }
    public static void invalidate(BuildingRecord mine){CACHE.remove(mine.mineExpansion());}
    public static boolean preparationCell(BuildingRecord mine,BlockPos at){
        if(!MineExpansionService.enabled(mine))return false;var step=MineExpansionService.next(mine);if(step==null)return false;
        var target=MineExpansionService.world(mine,step.local());
        for(var d:Direction.values())if(target.relative(d).equals(at))return true;
        if(MineFloorLoads.upperFloor(mine,step,at))return true;
        var floor=MineExpansionService.world(mine,step.floor());
        return at.getX()==floor.getX()&&at.getZ()==floor.getZ()&&at.getY()<=floor.getY()&&at.getY()>floor.getY()-FOUNDATION_DEPTH;
    }
    /** Existing explicit construction-debug mode retains its own free-construction contract. */
    static boolean debugAdvance(ServerLevel level,SettlementRecord s,BuildingRecord mine,Plan plan){
        var at=plan.next();if(at==null||!preparationCell(mine,at))return false;
        if(!com.hkin.exiledsettlement.debug.ConstructionForceWork.put(level,s,at,Blocks.COBBLESTONE.defaultBlockState()))return false;
        var h=mine.mineExpansion();h.supportBuilt(at,false);h.work=0;h.lastAction=level.getGameTime();h.reason="";
        SettlementSavedData.get(level).touch();invalidate(mine);return true;
    }
    public static String summary(BuildingRecord mine){
        var h=mine.mineExpansion();
        return "矿道扩建 "+h.cursor+"/"+MineExpansionService.steps().size()+" · 封水及地坪待施工 "+h.waterproofPending.size()+" 格\n"
                +(h.reason.isEmpty()?"矿工到场施工，仓库按工序供料":h.reason)+" · 封水及地坪已用圆石类 "+h.waterproofMaterials;
    }
    /** Called only at a normal miner action deadline, after real arrival and supply. */
    public static boolean build(ServerLevel level,SettlementSavedData data,SettlementRecord s,BuildingRecord mine,CitizenRecord citizen,SettlementCitizenEntity actor){
        invalidate(mine);var plan=inspect(level,s,mine);var h=mine.mineExpansion();
        if(!plan.problem().isEmpty()){h.reason=plan.problem();data.touch();return false;}
        var at=plan.next();if(at==null)return false;
        if(!preparationCell(mine,at)){h.reason="封水位置不属于当前矿道工序";data.touch();return false;}
        if(MineExpansionService.frontStations(mine).stream().noneMatch(p->Math.abs(actor.getY()-p.getY())<=1&&actor.distanceToSqr(p.getX()+.5,p.getY(),p.getZ()+.5)<2.25&&actor.canStandAtPosition(p))
                ||actor.isInWater()||!actor.onGround()||actor.getEyePosition().distanceToSqr(Vec3.atCenterOf(at))>REACH*REACH){
            h.reason="矿工尚未到达可安全封水的稳固站位："+at.toShortString();data.touch();return false;
        }
        if(MineExpansionService.face(level,mine,plan).space().occupied(level,actor)){
            h.reason="封水地坪位置有居民，等待让开";data.touch();return false;
        }
        var before=level.getBlockState(at);
        if(plan.reinforcement() ? !granular(before) : !before.isAir()&&!stillWater(before)){
            invalidate(mine);h.reason="矿井支护现场已改变，等待复查";data.touch();return false;
        }
        try (var intent=s.construction.start(level,s,mine.id(),"waterproof",at,Blocks.COBBLESTONE.defaultBlockState(),Items.COBBLESTONE,1);
             var payment=ConstructionOrder.reserve(level,s,mine.id(),citizen.id(),Items.COBBLESTONE,1)) {
            if(!intent.ready()){h.reason="矿场施工记录待核对";return false;}
            if (!payment.ready()) { h.reason="矿道封水、补地坪等待仓库补充圆石类材料";data.touch();return false; }
            if(!TimedConstructionService.put(level,at,Blocks.COBBLESTONE.defaultBlockState(),actor)){
                h.reason="封水、补地坪被保护事件阻止："+at.toShortString();data.touch();return false;
            }
            payment.commit();
            intent.commit();
        }
        if(plan.reinforcement())citizen.damageInventoryItem(CitizenEquipmentService.toolSlotForWork(citizen),1);
        h.supportBuilt(at,true);
        h.work=0;h.lastAction=level.getGameTime();h.reason="矿工已完成一格封水或地坪支护，继续扩建";
        com.hkin.exiledsettlement.debug.SaveAcceptanceService.action(level,citizen,"mine_waterproof",at,"minecraft:cobblestone",1);
        data.touch();invalidate(mine);return true;
    }
}
