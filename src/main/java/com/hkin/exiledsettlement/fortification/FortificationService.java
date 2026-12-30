package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.server.level.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import java.util.*;

public final class FortificationService {
    private FortificationService(){}
    private static final Map<BuildingBlueprintTemplate,Set<BlockPos>> PASSAGES=Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<BuildingBlueprintTemplate,Set<Long>> COLUMNS=Collections.synchronizedMap(new WeakHashMap<>());
    public static boolean type(BuildingType type){return type==BuildingType.CITY_WALL||type==BuildingType.CITY_GATE;}
    public static Set<Long> columns(BuildingBlueprintTemplate template){return COLUMNS.computeIfAbsent(template,t->{
        var out=new HashSet<Long>();for(var p:t.placements())if(p.mode().isFinalStructure()&&!p.state().isAir())out.add(BlockPos.asLong(p.position().getX(),0,p.position().getZ()));return Set.copyOf(out);
    });}
    public static boolean column(BuildingBlueprintTemplate t,BlockPos at){return columns(t).contains(BlockPos.asLong(at.getX(),0,at.getZ()));}
    public static BuildingBlueprintTemplate workTemplate(BuildingBlueprintTemplate base){
        var cells=new ArrayList<>(base.placements());var seen=new HashSet<BlockPos>();base.placements().forEach(p->seen.add(p.position()));
        var tops=new HashMap<Long,BlockPos>();
        for(var p:base.placements())if(p.mode().isFinalStructure()&&!p.state().isAir()){
            long key=BlockPos.asLong(p.position().getX(),0,p.position().getZ());var old=tops.get(key);if(old==null||old.getY()<p.position().getY())tops.put(key,p.position());
        }
        var air=new LinkedHashSet<BlockPos>();
        for(var top:tops.values())for(int h=1;h<=2;h++)air.add(top.above(h));
        if(base.type()==BuildingType.CITY_GATE)for(var floor:passageFloors(base))for(int h=1;h<=4;h++)air.add(floor.above(h));
        var junction=CustomTemplateSnapshot.fortificationData(base);
        for(long p:junction.getLongArray("JunctionClearances"))air.add(BlockPos.of(p));
        for(long p:junction.getLongArray("JunctionProtected"))air.remove(BlockPos.of(p));
        for(var p:air)if(seen.add(p))cells.add(new BlueprintPlacement(p,net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),null,BlueprintPlacementMode.CLEARANCE));
        var work=new BuildingBlueprintTemplate(base.type(),base.anchor(),base.facing(),base.width(),base.depth(),base.height(),base.minCorner(),base.maxCorner(),0,cells,base.entrances());
        CustomTemplateSnapshot.inheritFortificationData(base,work);return work;
    }
    public static BlockPos root(BlockPos at,BlockState state){return at.relative(state.getValue(CityGateBlock.FACING).getClockWise(),-state.getValue(CityGateBlock.COLUMN)).below(state.getValue(CityGateBlock.ROW));}
    public static boolean panel(BlockState state){return state.getBlock() instanceof CityGateBlock;}
    public static boolean passableCover(BlockState state){return panel(state);}
    public static boolean sealedBetween(ServerLevel level,SettlementRecord s,BlockPos from,BlockPos target){
        if(target==null)return false;
        for(var b:s.buildings())if(b.active()&&!b.demolitionQueued()&&b.type()==BuildingType.CITY_GATE&&b.customTemplate()!=null){
            var template=b.customTemplate().template();
            for(var cell:template.placements())if(panel(cell.state())&&cell.state().getValue(CityGateBlock.COLUMN)==0&&cell.state().getValue(CityGateBlock.ROW)==0){
                var root=cell.position();if(!level.hasChunkAt(root)||Math.abs(from.getY()-root.getY())>3)continue;
                var state=level.getBlockState(root);if(!panel(state)||state.getValue(CityGateBlock.MODE)!=2)continue;
                var normal=state.getValue(CityGateBlock.FACING);var side=normal.getClockWise();
                double a=(from.getX()-root.getX())*normal.getStepX()+(from.getZ()-root.getZ())*normal.getStepZ();
                double z=(target.getX()-root.getX())*normal.getStepX()+(target.getZ()-root.getZ())*normal.getStepZ();
                if(a==z||a*z>0)continue;
                double t=a/(a-z);
                double across=(from.getX()-root.getX()+(target.getX()-from.getX())*t)*side.getStepX()
                    +(from.getZ()-root.getZ()+(target.getZ()-from.getZ())*t)*side.getStepZ();
                if(across>=-.5&&across<=2.5)return true;
            }
        }return false;
    }
    private static List<BlockPos> parts(ServerLevel level,BlockPos root){
        var state=level.getBlockState(root);if(!panel(state)||state.getValue(CityGateBlock.COLUMN)!=0||state.getValue(CityGateBlock.ROW)!=0)return List.of();
        var result=new ArrayList<BlockPos>();var side=state.getValue(CityGateBlock.FACING).getClockWise();
        for(int col=0;col<3;col++)for(int row=0;row<4;row++){
            var at=root.relative(side,col).above(row);if(!level.hasChunkAt(at))return List.of();
            var s=level.getBlockState(at);
            if(!panel(s)||s.getValue(CityGateBlock.FACING)!=state.getValue(CityGateBlock.FACING)||s.getValue(CityGateBlock.COLUMN)!=col||s.getValue(CityGateBlock.ROW)!=row)return List.of();
            result.add(at);
        }return result;
    }
    public static boolean change(ServerLevel level,BlockPos root,int mode,boolean open,LivingEntity actor){
        if(mode<0||mode>2)return false;
        if(!open && routeUnderConstruction(level,root))return false;
        var positions=parts(level,root);if(positions.size()!=12)return false;
        if(!open)for(var at:positions)if(!level.getEntities((Entity)null,new AABB(at),e->e instanceof LivingEntity && e.isAlive()&&!e.isSpectator()).isEmpty())return false;
        var snapshots=new ArrayList<BlockSnapshot>();
        for(var at:positions){var before=level.getBlockState(at);var desired=before.setValue(CityGateBlock.MODE,mode).setValue(CityGateBlock.OPEN,open);if(before==desired)continue;
            var snap=BlockSnapshot.create(level.dimension(),level,at,Block.UPDATE_CLIENTS);snapshots.add(snap);
            if(!level.setBlock(at,desired,Block.UPDATE_ALL)||EventHooks.onBlockPlace(actor,snap,Direction.UP)){
                for(int i=snapshots.size()-1;i>=0;i--)snapshots.get(i).restore(Block.UPDATE_ALL);return false;
            }
        }return true;
    }
    public static void cycle(ServerLevel level,BlockPos at,ServerPlayer player){
        var s=SettlementSavedData.get(level).findContaining(at).orElse(null);
        if(s==null||!s.active()||!s.isMember(player.getUUID())){message(player,"没有此聚落的城门管理权限");return;}
        var state=level.getBlockState(at);var root=root(at,state);int mode=(state.getValue(CityGateBlock.MODE)+1)%3;
        if(mode!=0 && routeUnderConstruction(level,root)){message(player,"整条墙线仍在施工，城门暂时保持常开，供居民出入");return;}
        boolean open=mode==0||mode==1 && friendlyNear(level,s,root);
        if(change(level,root,mode,open,player))message(player,List.of("城门：常开","城门：自动通行，居民和聚落成员靠近时开启","城门：封闭，出城任务需要等待或绕行").get(mode));
        else message(player,"城门暂未切换：门体未完整、通道有人或保护拒绝，请稍后重试");
    }
    private static void message(ServerPlayer player,String text){player.displayClientMessage(net.minecraft.network.chat.Component.literal(text),true);}
    private static boolean routeUnderConstruction(ServerLevel level,BlockPos root){
        var s=SettlementSavedData.get(level).findContaining(root).orElse(null);if(s==null)return false;
        for(var b:s.blueprints())if(!b.cancellationQueued()&&b.customTemplate()!=null&&b.type()==BuildingType.CITY_GATE){
            var t=b.customTemplate().template();var p=t.placementAt(root);
            if(p!=null&&panel(p.state())&&FortificationConstruction.route(t))return true;
        }
        return false;
    }
    private static boolean friendlyNear(ServerLevel level,SettlementRecord s,BlockPos root){
        return !level.getEntities((Entity)null,new AABB(root).inflate(6,2,6),e->e.isAlive()&&!e.isSpectator() &&
            (e instanceof ServerPlayer p && s.isMember(p.getUUID()) || e instanceof SettlementCitizenEntity c && s.id().equals(CitizenProjectionService.settlementId(c)))).isEmpty();
    }
    public static void gateTick(ServerLevel level,BlockPos root){
        var state=level.getBlockState(root);if(!panel(state)||state.getValue(CityGateBlock.MODE)!=1)return;
        var s=SettlementSavedData.get(level).findContaining(root).orElse(null);
        if(s==null||!s.active())return;
        boolean open=friendlyNear(level,s,root);
        if(state.getValue(CityGateBlock.OPEN)!=open)change(level,root,1,open,null);
    }
    /** Gate floors remain structural property; roads may reuse only this precise, fixed-height corridor. */
    public static boolean passage(BuildingBlueprintTemplate t,BlockPos p){
        if(t.type()!=BuildingType.CITY_GATE)return false;
        return passageFloors(t).contains(p);
    }
    public static Set<BlockPos> passageFloors(BuildingBlueprintTemplate t){return PASSAGES.computeIfAbsent(t,template->{
        var floors=new HashSet<BlockPos>();var normal=template.facing();
        var metadata=CustomTemplateSnapshot.fortificationData(template);
        if(metadata.contains("ResolvedGates",net.minecraft.nbt.Tag.TAG_LIST)){
            var gates=metadata.getList("ResolvedGates",net.minecraft.nbt.Tag.TAG_COMPOUND);
            if(gates.size()>4)return Set.of();
            for(int i=0;i<gates.size();i++){
                var gate=gates.getCompound(i);var facing=Direction.byName(gate.getString("Facing"));int depth=gate.getInt("Depth");
                if(facing==null||!facing.getAxis().isHorizontal()||(depth!=1&&depth!=4))continue;
                var center=BlockPos.of(gate.getLong("Center")).atY(gate.getInt("Surface"));var lateral=facing.getClockWise();
                var expected=new HashSet<BlockPos>();boolean valid=true;
                for(int side=-3;side<depth+3;side++)for(int width=-1;width<=1;width++){
                    var at=center.relative(facing.getOpposite(),side).relative(lateral,width);var goal=template.placementAt(at);
                    if(goal==null||!goal.mode().isFinalStructure()||goal.state().isAir()){valid=false;break;}
                    expected.add(at);
                }
                // A corridor is associated with its own gate plane, never the bounding box of the whole wall.
                var plane=center.relative(facing.getOpposite(),depth==4?1:0);
                for(int width=-1;width<=1;width++)for(int row=1;row<=4;row++){
                    var at=plane.relative(lateral,width).above(row);var goal=template.placementAt(at);
                    if(goal==null||!panel(goal.state())||goal.state().getValue(CityGateBlock.FACING)!=facing
                            ||goal.state().getValue(CityGateBlock.COLUMN)!=width+1||goal.state().getValue(CityGateBlock.ROW)!=row-1)valid=false;
                }
                if(valid)floors.addAll(expected);
            }
            return Set.copyOf(floors);
        }
        if(template.entrances().size()!=2)return Set.of();
        int boundaryA=template.entrances().get(0).position().getX()*normal.getStepX()+template.entrances().get(0).position().getZ()*normal.getStepZ();
        int boundaryB=template.entrances().get(1).position().getX()*normal.getStepX()+template.entrances().get(1).position().getZ()*normal.getStepZ();
        for(var cell:template.placements())if(panel(cell.state())&&cell.state().getValue(CityGateBlock.ROW)==0){
            var floor=cell.position().below();
            for(int distance=-4;distance<=4;distance++){
                var at=floor.relative(normal,distance);var goal=template.placementAt(at);
                int coordinate=at.getX()*normal.getStepX()+at.getZ()*normal.getStepZ();
                if(coordinate>Math.min(boundaryA,boundaryB)&&coordinate<Math.max(boundaryA,boundaryB)
                    && goal!=null && goal.mode().isFinalStructure()&&!goal.state().isAir())floors.add(at);
            }
        }return Set.copyOf(floors);
    });}
    /** The two sides are reported independently. This does not start a planner or claim an unbuilt gate is usable. */
    public static String connectionSummary(ServerLevel level,SettlementRecord s,BuildingBlueprintTemplate template){
        var data=CustomTemplateSnapshot.fortificationData(template);
        var gates=data.getList("ResolvedGates",net.minecraft.nbt.Tag.TAG_COMPOUND);var text=new StringBuilder();
        for(int i=0;i<gates.size();i++){
            var g=gates.getCompound(i);text.append("\n城门 ").append(i+1).append("：城外 ")
                .append(connectionAt(level,s,BlockPos.of(g.getLong("EntranceOutside")).below()))
                .append("；城内 ").append(connectionAt(level,s,BlockPos.of(g.getLong("EntranceInside")).below()));
        }
        if(!gates.isEmpty())text.append("\n门体建成后开放真实通道；两侧道路独立施工，关门不撤销道路登记。");
        return text.toString();
    }
    private static String connectionAt(ServerLevel level,SettlementRecord s,BlockPos floor){
        var roads=com.hkin.exiledsettlement.road.RoadSpaceData.get(level);
        if(level.hasChunkAt(floor)&&roads.contains(floor)&&com.hkin.exiledsettlement.road.RoadSurfaceProfile.usable(level,floor))return "已有路面，门体待建";
        if(s.autoRoads().routes.values().stream().anyMatch(r->!r.suppressed&&r.cellInColumn(floor)!=null))return "已有道路计划，待衔接";
        return "接路待规划（可先建门）";
    }
    public static boolean passage(SettlementRecord s,BlockPos p){
        for(var b:s.buildings())if(b.active()&&!b.demolitionQueued()&&b.type()==BuildingType.CITY_GATE && b.customTemplate()!=null && passage(b.customTemplate().template(),p))return true;
        return false;
    }
    public static boolean roadReady(ServerLevel level,SettlementRecord s,BlockPos p){
        if(!passage(s,p)||!level.hasChunkAt(p)||!com.hkin.exiledsettlement.road.RoadSurfaceProfile.usable(level,p))return false;
        for(int h=1;h<=4;h++){var state=level.getBlockState(p.above(h));if(!state.getFluidState().isEmpty() || !state.getCollisionShape(level,p.above(h)).isEmpty()&&!panel(state))return false;}
        return true;
    }
    public static boolean validate(ServerLevel level,BuildingRecord building){
        var t=BlueprintTemplates.createForBuilding(building);
        boolean intact=t.placements().stream().filter(p->p.mode().isFinalStructure()).allMatch(p->level.hasChunkAt(p.position())&&BlueprintService.matchesPlacedState(level.getBlockState(p.position()),p.state()));
        if(intact && building.type()==BuildingType.CITY_GATE){
            var floors=List.copyOf(passageFloors(t));
            com.hkin.exiledsettlement.road.RoadSpaceData.get(level).addAll(floors,com.hkin.exiledsettlement.road.RoadTier.LEVEL_2);
        }
        return building.updateFunction(intact,intact?BuildingStatus.OPERATIONAL:BuildingStatus.CONSTRUCTION_BLOCKED,0,List.of());
    }
}
