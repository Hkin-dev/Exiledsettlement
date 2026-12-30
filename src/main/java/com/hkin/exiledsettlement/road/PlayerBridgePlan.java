package com.hkin.exiledsettlement.road;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.terrain.*;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import java.util.*;

/** Frozen geometry, separately admitted work. No planner operation places a world block. */
public final class PlayerBridgePlan {
    public final BlockPos first,second;
    public final boolean alongX;
    public final int width,start,end,sideMin;
    public int surface;
    public final boolean automaticHeight;
    public final boolean buildingModel;
    private boolean categoryPrice=true;
    public int workBottom;
    private int workTop;
    private BridgeBankSurvey bankSurvey;
    private int nearRampStart,farRampStart;
    public final List<TerrainProject.Step> steps=new ArrayList<>();
    public final List<Integer> phases=new ArrayList<>(),rows=new ArrayList<>();
    public final Set<BlockPos> beams=new LinkedHashSet<>(),anchors=new LinkedHashSet<>(),deck=new LinkedHashSet<>(),rails=new LinkedHashSet<>(),walk=new LinkedHashSet<>();
    public final BitSet admitted=new BitSet();
    public final BridgeExcavation excavation=new BridgeExcavation();
    public int frontier,phase,suggestedSurface;
    public boolean paused;
    public BridgeConstructionSequence sequence;
    private int cachedProgress=-1;
    
    private int column,nearLength,farLength,nearGround,farGround;
    private boolean initialized;
    public boolean ready;
    public String problem="";
    public BlockPos conflict;
    // A preview reads more cells than it writes. Empty headroom and
    // the rock under a pier are not paid steps, but both must still exist
    // at confirmation. Discard the read set once the order is published.
    private final Map<BlockPos,BlockState> surveyed=new LinkedHashMap<>();
    private final Set<BlockPos> bearing=new LinkedHashSet<>();
    public PlayerBridgePlan(BlockPos a,BlockPos b,boolean alongX,int surface){
        this(a,b,alongX,surface,true);
    }
    public PlayerBridgePlan(BlockPos a,BlockPos b,boolean alongX,int surface,boolean buildingModel){
        this.buildingModel=buildingModel;
        suggestedSurface=surface;first=a.immutable();second=b.immutable();this.alongX=alongX;automaticHeight=surface==Integer.MIN_VALUE;this.surface=automaticHeight?(buildingModel?a.getY()+1:Math.max(a.getY(),b.getY())+1):surface;
        workBottom=this.surface-2;
        workTop=this.surface;
        suggestedSurface=this.surface;
        nearRampStart=alongX?Math.min(a.getX(),b.getX()):Math.min(a.getZ(),b.getZ());farRampStart=alongX?Math.max(a.getX(),b.getX()):Math.max(a.getZ(),b.getZ());
        start=Math.min(longitudinal(a),longitudinal(b));end=Math.max(longitudinal(a),longitudinal(b));
        sideMin=Math.min(side(a),side(b));width=Math.abs(side(a)-side(b))+1;
        if(width<(buildingModel?3:5) || !buildingModel && end-start<1)problem=buildingModel?"桥面至少需要3格宽（含两侧护栏和1格通道）":"桥体至少需要2格长、3格净宽（含两侧护栏共5格）；桥头由系统适配";
    }
    public int longitudinal(BlockPos p){return alongX?p.getX():p.getZ();}
    private int side(BlockPos p){return alongX?p.getZ():p.getX();}
    public BlockPos at(int row,int lateral,int y){return alongX?new BlockPos(row,y,lateral):new BlockPos(lateral,y,row);}
    public int minRow(){return start-nearLength;}
    public int maxRow(){return end+farLength;}
    public int columnCount(){return (maxRow()-minRow()+1)*width;}
    private void fail(String why,BlockPos at){problem=why+"："+at.toShortString();conflict=at.immutable();}
    public void survey(ServerLevel l,SettlementRecord s,int budget){
        if(ready || !problem.isEmpty())return;
        if(sequence!=null){problem=sequence.verifySlice(l,this);ready=problem.isEmpty() && sequence.verified();return;}
        if(!initialized){
            if(buildingModel){nearGround=surface;farGround=surface;initialized=true;return;}
            if(bankSurvey==null)bankSurvey=new BridgeBankSurvey();
            if(!bankSurvey.advance(l,s,this,budget)){
                if(!bankSurvey.problem.isEmpty()){problem=bankSurvey.problem;conflict=bankSurvey.conflict;}
                return;
            }
            nearGround=bankSurvey.near.ground();farGround=bankSurvey.far.ground();
            nearLength=start-bankSurvey.near.outer();farLength=bankSurvey.far.outer()-end;
            nearRampStart=bankSurvey.near.rampStart();farRampStart=bankSurvey.far.rampStart();
            suggestedSurface=Math.max(surface,suggestedSurface);initialized=true;
            return;
        }
        long deadline=System.nanoTime()+2_000_000;
        for(int n=0;n<budget && column<columnCount() && (n==0 || System.nanoTime()<deadline);n++){
            int r=minRow()+column/width,t=sideMin+column%width;
            int y=heightAt(r);
            if(!(buildingModel?surveyBuildingColumn(l,s,r,t,y):surveyColumn(l,s,r,t,y)))return;
            column++;
        }
        if(column==columnCount()){
            // Stable IDs for the ordered foundation, deck and rail streams.
            var order=new ArrayList<Integer>();for(int i=0;i<steps.size();i++)order.add(i);
            order.sort(Comparator.comparingInt((Integer i)->phases.get(i)).thenComparingInt(i->direction()*rows.get(i))
                    .thenComparingInt(i->steps.get(i).fill()?1:0)
                    .thenComparingInt(i->steps.get(i).fill()?steps.get(i).position().getY():-steps.get(i).position().getY()));
            var copy=new ArrayList<>(steps);var ps=new ArrayList<>(phases);var rs=new ArrayList<>(rows);
            steps.clear();phases.clear();rows.clear();for(int i:order){steps.add(copy.get(i));phases.add(ps.get(i));rows.add(rs.get(i));}
            var overlap=orderConflict(s);if(!overlap.isEmpty()){problem=overlap;return;}
            sequence=new BridgeConstructionSequence(this);problem=sequence.verifySlice(l,this);ready=problem.isEmpty() && sequence.verified();
        }
    }
    private boolean permitted(ServerLevel l,SettlementRecord s,BlockPos p){return obstruction(l,s,p).isEmpty();}
    static int dryHeight(ServerLevel level,BlockPos water) {
        int top=water.getY();
        while(top+1<level.getMaxBuildHeight() && TerrainService.replaceableWater(level.getBlockState(water.atY(top+1))))top++;
        return top+1;
    }
    boolean floodedAt(int y) {
        return surveyed.entrySet().stream().anyMatch(e->e.getKey().getY()>=y && !e.getValue().getFluidState().isEmpty());
    }
    private String obstruction(ServerLevel l,SettlementRecord s,BlockPos p){
        if(!s.contains(p))return "超出聚落领地";
        if(!l.hasChunkAt(p))return "地形尚未加载";
        if(l.isOutsideBuildHeight(p))return "超出世界高度";
        if(s.community().danger(p) || !buildingModel && (s.decorations().forbidden(p) || s.terrain().suppressed.contains(p.asLong())) || p.equals(s.corePosition()))return "此处已禁止施工";
        if(s.buildings().stream().anyMatch(b->b.active() && b.containsColumn(p))
                || s.formalBlueprints().stream().anyMatch(b->!b.cancellationQueued() && b.containsColumn(p)))return "占用已有建筑或建筑预留范围";
        if(BridgeService.column(s,p))return "占用已有桥梁";
        var v=l.getBlockState(p);var name=net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(v.getBlock()).toString();
        if(!v.getFluidState().isEmpty()){
            if(!TerrainService.replaceableWater(v))return "遇到熔岩或不可置换的含水方块，请绕开该位置（"+name+"）";
            if(!buildingModel || p.getY()>=surface){
                return "通道被水淹没，站立高度须升至至少 "+dryHeight(l,p)+" 格后复查";
            }
        }
        // Player explicitly authorizes non-building clearance in the confirmed
        // bridge volume. SiteClearance performs real breaking and captures
        // container contents; its item conservation has an independent GameTest.
        // World/permission checks and conflicting order checks remain in force.
        if(v.getDestroySpeed(l,p)<0)return "原版不可破坏方块无法施工（"+name+"）";
        return "";
    }
    record Obstruction(String reason,BlockPos position) {}
    Obstruction columnObstruction(ServerLevel l,SettlementRecord s,int row,int lateral,int y,boolean bank,int floor){
        if(bank && !FarmEarthworkPlan.support(l,at(row,lateral,floor)))return new Obstruction("岸基没有稳定支撑",at(row,lateral,floor));
        for(int h=bank?Math.min(floor+1,y-2):y-2;h<=Math.max(y+3,bank?floor:y+3);h++){
            var p=at(row,lateral,h);var why=obstruction(l,s,p);
            if(!why.isEmpty())return new Obstruction(why,p);
        }
        return null;
    }
    private void add(ServerLevel l,BlockPos p,BlockState target,int phase,int row,BlockState original){
        surveyed.putIfAbsent(p.immutable(),l.getBlockState(p));
        if(!target.isAir() || !original.isAir()){
            steps.add(new TerrainProject.Step(p,target,original));phases.add(phase);rows.add(row);
            workTop=Math.max(workTop,p.getY());
        }
    }
    private boolean pierRow(int row){return row==end || (row-start)%6==0;}

    /** The cap on a shallow bank can rest on the bank itself, with zero
     * masonry courses. That is still a structural bearing after reload. */
    boolean onPier(BlockPos p){
        if(!buildingModel || p.getY()>surface-2 || !pierRow(longitudinal(p)))return false;
        int side=alongX?p.getZ():p.getX();
        return (side==sideMin || side==sideMin+width-1)
                && (p.getY()==surface-2 || anchors.contains(p));
    }
    static boolean soundBearing(ServerLevel level,BlockPos bed){
        if(level.isOutsideBuildHeight(bed) || !level.hasChunkAt(bed))return false;
        var state=level.getBlockState(bed);
        return com.hkin.exiledsettlement.terrain.TerrainSurface.bearing(level,bed)
                && !state.is(net.minecraft.tags.BlockTags.LOGS) && !state.is(net.minecraft.tags.BlockTags.LEAVES)
                && !state.hasBlockEntity();
    }
    /** Selected rectangle is the complete deck. Only sparse edge pillars reach the ground. */
    private boolean surveyBuildingColumn(ServerLevel l,SettlementRecord s,int row,int lateral,int y){
        var beam=at(row,lateral,y-2);
        for(int h=y-2;h<=y+3;h++){
            var p=beam.atY(h);var why=obstruction(l,s,p);
            if(!why.isEmpty()){fail(why,p);return false;}
        }
        boolean edge=lateral==sideMin || lateral==sideMin+width-1;
        boolean pierRow=pierRow(row);
        boolean pillar=edge && pierRow;
        boolean detailed=BridgePalette.timberDetails;
        BlockState masonry=(detailed?Blocks.STONE_BRICKS:BridgePalette.abutment).defaultBlockState();
        if(pillar){
            int bottom=y-3;
            for(;bottom>=l.getMinBuildHeight();bottom--){
                var p=beam.atY(bottom);var why=obstruction(l,s,p);
                if(!why.isEmpty()){fail(why,p);return false;}
                if(soundBearing(l,p))break;
            }
            if(bottom<l.getMinBuildHeight()){fail("支撑柱下方在世界高度内没有地面",beam);return false;}
            var bed=beam.atY(bottom);
            // These strata carry the load but are not part of the order.
            // Include them in the read set so a changed base invalidates the
            // quote even if the top layer still appears to be in place.
            var base=com.hkin.exiledsettlement.terrain.TerrainSurface.bearingBase(l,bed);
            if(base==null){fail("支撑柱下方的承重层不稳定",bed);return false;}
            for(var at=bed;at.getY()>=base.getY();at=at.below()){
                bearing.add(at);
                surveyed.put(at,l.getBlockState(at));
            }
            workBottom=Math.min(workBottom,bottom+1);
            for(int h=bottom+1;h<y-2;h++){
                var p=beam.atY(h);var original=l.getBlockState(p);
                if(TerrainService.replaceableWater(original))add(l,p,masonry,0,row,original);
                else {
                    if(!original.isAir())add(l,p,Blocks.AIR.defaultBlockState(),0,row,original);
                    add(l,p,masonry,0,row,Blocks.AIR.defaultBlockState());
                }
                anchors.add(p);beams.add(p);
            }
        }
        for(int h=y+3;h>=y-1;h--){var p=beam.atY(h);var existing=l.getBlockState(p);
            if(!TerrainService.replaceableWater(existing))add(l,p,Blocks.AIR.defaultBlockState(),0,row,existing);}
        var original=l.getBlockState(beam);
        if(!original.isAir() && !TerrainService.replaceableWater(original))add(l,beam,Blocks.AIR.defaultBlockState(),0,row,original);
        Direction forward=alongX?Direction.EAST:Direction.SOUTH;
        var timber=(detailed && pierRow?Blocks.STRIPPED_SPRUCE_LOG:BridgePalette.beam).defaultBlockState();
        if(timber.hasProperty(RotatedPillarBlock.AXIS))timber=timber.setValue(RotatedPillarBlock.AXIS,
                detailed && pierRow?forward.getClockWise().getAxis():forward.getAxis());
        add(l,beam,timber,0,row,TerrainService.replaceableWater(original)?original:Blocks.AIR.defaultBlockState());beams.add(beam);
        var top=beam.above();var topOriginal=l.getBlockState(top);
        var runningBoard=detailed && (lateral==sideMin+1 || lateral==sideMin+width-2);
        add(l,top,(runningBoard?Blocks.SPRUCE_PLANKS:BridgePalette.deck).defaultBlockState(),1,row,TerrainService.replaceableWater(topOriginal)?topOriginal:Blocks.AIR.defaultBlockState());deck.add(top);
        if(edge){
            var rail=top.above();
            Block railBlock=detailed?(pillar?Blocks.STRIPPED_SPRUCE_LOG:Blocks.SPRUCE_FENCE):BridgePalette.rail;
            addRail(l,rail,railBlock,row);
            if(detailed && pillar){
                boolean terminal=row==start || row==end;
                addRail(l,rail.above(),terminal?Blocks.POLISHED_ANDESITE_SLAB:Blocks.STRIPPED_SPRUCE_LOG,row);
                if(!terminal)addRail(l,rail.above(2),Blocks.LANTERN,row);
            }
            if(detailed && !pillar){
                int fromPrevious=(row-start)%6,toNext=Math.min(6-fromPrevious,end-row);
                int distance=Math.min(fromPrevious,toNext);
                var brace=beam.below();
                if(distance<=2 && l.getBlockState(brace).isAir() && permitted(l,s,brace)){
                    Direction facing=fromPrevious<=toNext?forward.getOpposite():forward;
                    var target=distance==1?Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS,forward.getAxis()):
                            Blocks.SPRUCE_STAIRS.defaultBlockState().setValue(StairBlock.HALF,Half.TOP).setValue(StairBlock.FACING,facing);
                    add(l,brace,target,0,row,Blocks.AIR.defaultBlockState());beams.add(brace);
                    workBottom=Math.min(workBottom,brace.getY());
                }
            }
        }
        else walk.add(top);
        return true;
    }
    private void addRail(ServerLevel level,BlockPos position,Block block,int row){
        add(level,position,block.defaultBlockState(),2,row,Blocks.AIR.defaultBlockState());
        rails.add(position);
    }
    private boolean surveyColumn(ServerLevel l,SettlementRecord s,int row,int lateral,int y){
        var beam=at(row,lateral,y-2);
        var sampled=bankSurvey.column(row,lateral);
        int floor=sampled.floor();boolean bank=sampled.dry() && (row<=nearRampStart || row>=farRampStart);
        var blocked=columnObstruction(l,s,row,lateral,y,bank,floor);
        if(blocked!=null){fail(blocked.reason(),blocked.position());return false;}
        if(!l.getFluidState(beam).isEmpty())suggestedSurface=Math.max(suggestedSurface,l.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,beam.getX(),beam.getZ())+2);
        if(bank){
            var soil=beam.atY(floor);if(!l.getBlockState(soil).getFluidState().isEmpty() || !FarmEarthworkPlan.support(l,soil)){
                fail("岸基或接坡没有全宽陆地支撑，请延长两端",soil);return false;}
            for(int h=Math.min(floor+1,y-2);h<y-2;h++){
                var p=beam.atY(h);
                var existing=l.getBlockState(p);
                if(!existing.isAir())add(l,p,Blocks.AIR.defaultBlockState(),0,row,existing);
                add(l,p,BridgePalette.abutment.defaultBlockState(),0,row,Blocks.AIR.defaultBlockState());anchors.add(p);beams.add(p);
            }
        }else{
            // The suspended body may cross water, dry valleys, roads or islands.
            // It never grows pillars down to the terrain below it.
        }
        // Clear the lower construction walk and final four-block headroom, locally as each row arrives.
        for(int h=Math.max(y+3,bank?floor:y+3);h>=y-1;h--){
            var p=beam.atY(h);
            add(l,p,Blocks.AIR.defaultBlockState(),0,row,l.getBlockState(p));
        }
        var original=l.getBlockState(beam);if(!original.isAir())add(l,beam,Blocks.AIR.defaultBlockState(),0,row,original);
        var timber=BridgePalette.beam.defaultBlockState();if(timber.hasProperty(RotatedPillarBlock.AXIS))timber=timber.setValue(RotatedPillarBlock.AXIS,alongX?Direction.Axis.X:Direction.Axis.Z);
        add(l,beam,bank?BridgePalette.abutment.defaultBlockState():timber,0,row,Blocks.AIR.defaultBlockState());beams.add(beam);if(bank)anchors.add(beam);
        var top=beam.above();BlockState target=BridgePalette.deck.defaultBlockState();
        boolean ramp=row<nearRampStart || row>farRampStart;int delta=row<nearRampStart?nearGround-surface:farGround-surface;
        int distance=row<nearRampStart?nearRampStart-row:row-farRampStart;
        if(ramp && delta!=0 && distance<=2*Math.abs(delta) && distance%2==1){
            Direction out=alongX?(row<nearRampStart?Direction.WEST:Direction.EAST):(row<nearRampStart?Direction.NORTH:Direction.SOUTH);
            target=BridgePalette.stair.defaultBlockState().setValue(StairBlock.FACING,delta>0?out:out.getOpposite());
        }
        add(l,top,target,1,row,Blocks.AIR.defaultBlockState());deck.add(top);
        if(lateral==sideMin || lateral==sideMin+width-1){
            // Rails continue over the final landing but never close either end.
            var rail=top.above();add(l,rail,BridgePalette.rail.defaultBlockState(),2,row,Blocks.AIR.defaultBlockState());rails.add(rail);
        }else walk.add(top);
        return true;
    }
    public int direction(){return longitudinal(first)<=longitudinal(second)?1:-1;}
    public boolean originHigh(){return direction()<0;}
    public int heightAt(int row){
        if(row<nearRampStart)return surface+Integer.signum(nearGround-surface)*Math.min(Math.abs(nearGround-surface),(nearRampStart-row)/2);
        if(row>farRampStart)return surface+Integer.signum(farGround-surface)*Math.min(Math.abs(farGround-surface),(row-farRampStart)/2);
        return surface;
    }
    static final int WORK_MARGIN=4;
    public boolean inWorkArea(BlockPos feet){
        if(buildingModel)return longitudinal(feet)>=start-WORK_MARGIN && longitudinal(feet)<=end+WORK_MARGIN
                && side(feet)>=sideMin-WORK_MARGIN && side(feet)<=sideMin+width-1+WORK_MARGIN
                && feet.getY()>=workBottom-WORK_MARGIN && feet.getY()<=workTop+WORK_MARGIN;
        int distance=direction()*(longitudinal(feet)-(originHigh()?maxRow():minRow()));
        return distance>=-5 && distance<=-1 && side(feet)>=sideMin-2 && side(feet)<=sideMin+width+1
                && Math.abs(feet.getY()-shore(originHigh()).getY())<=2;
    }
    public List<BlockPos> stagingArea(){
        if(buildingModel)return List.of();
        var area=new ArrayList<BlockPos>();int row=originHigh()?maxRow():minRow(),ground=shore(originHigh()).getY();
        for(int back=1;back<=5;back++)for(int lateral=sideMin-2;lateral<=sideMin+width+1;lateral++)
            for(int dy=-2;dy<=2;dy++)area.add(at(row-direction()*back,lateral,ground+dy));
        return List.copyOf(area);
    }
    public boolean supplyingBank(BlockPos at){return buildingModel || (originHigh()?longitudinal(at)>end:longitudinal(at)<start);}
    public List<Integer> activeIndices(TerrainProject p){refresh(p);var batch=sequence.forAction(frontier);return batch==null?List.of():batch.actions();}
    public List<BlockPos> workArea(TerrainProject p,BlockPos target){
        refresh(p);var batch=sequence.forAction(frontier);
        if(batch==null || batch.actions().stream().noneMatch(i->p.steps.get(i).position().equals(target)))return List.of();
        return batch.workArea();
    }
    public BlockPos shore(boolean high){int row=high?maxRow()+1:minRow()-1;return at(row,sideMin+width/2,high?farGround:nearGround);}
    public Map<net.minecraft.world.item.Item,Integer> requirements(){var out=new LinkedHashMap<net.minecraft.world.item.Item,Integer>();for(var step:steps)if(step.fill())out.merge(categoryPrice?com.hkin.exiledsettlement.blueprint.CivilMaterials.charge(step.target(),true):step.target().getBlock().asItem(),1,Integer::sum);return out;}
    public String description(){if(buildingModel)return
            "沿"+(alongX?"东西":"南北")+"方向通行，桥长"+(end-start+1)+"格，净宽"+(width-2)+"格（含护栏"+width+"格），桥面站立高度"+surface
            +(end-start+1==width?"。正方形选区可切换方向，护栏与接路随之转向":"")
            +"。框内为桥面，支撑柱设在两侧下方。桥头不外延，两岸接路另行施工。确认后从仓库扣料。";
        return "所选桥体长"+(end-start+1)+"格，净宽"+(width-2)+"格（含护栏"+width+"格），桥面站立高度"+surface
            + (initialized || ready?"；自动接岸范围向两端延伸"+nearLength+" / "+farLength+"格（黄色预览）":"；桥头尚未适配成功，最终延伸范围未确定")
            +"；无需框选岸基。首个选点方向为施工起岸；确认后从仓库扣料，工人到桥头逐排施工。";}
    public CompoundTag save(){var t=new CompoundTag();t.putLong("First",first.asLong());t.putLong("Second",second.asLong());t.putBoolean("X",alongX);t.putInt("Surface",surface);
        t.putBoolean("BuildingModel",buildingModel);t.putInt("WorkBottom",workBottom);
        t.putBoolean("Paused",paused);t.putInt("SequenceVersion",buildingModel?4:3);t.putInt("NearRampStart",nearRampStart);t.putInt("FarRampStart",farRampStart);t.putInt("NearGround",nearGround);t.putInt("FarGround",farGround);t.putInt("Near",nearLength);t.putInt("Far",farLength);t.putIntArray("Phases",phases);t.putIntArray("Rows",rows);excavation.save(t);t.putLongArray("Admitted",admitted.toLongArray());t.putInt("Frontier",frontier);t.putInt("Phase",phase);return t;}
    public static PlayerBridgePlan load(CompoundTag t,TerrainProject p){var b=new PlayerBridgePlan(BlockPos.of(t.getLong("First")),BlockPos.of(t.getLong("Second")),t.getBoolean("X"),t.getInt("Surface"),t.getBoolean("BuildingModel"));
        b.categoryPrice=p.categoryPrice();b.workBottom=t.contains("WorkBottom")?t.getInt("WorkBottom"):b.surface-2;
        b.nearRampStart=t.contains("NearRampStart")?t.getInt("NearRampStart"):b.start;b.farRampStart=t.contains("FarRampStart")?t.getInt("FarRampStart"):b.end;
        b.paused=t.getBoolean("Paused");b.nearGround=t.getInt("NearGround");b.farGround=t.getInt("FarGround");b.nearLength=t.getInt("Near");b.farLength=t.getInt("Far");b.steps.addAll(p.steps);
        // Derive both old and new orders' upper work boundary from
        // real clearance, rail and lighting rows, as for any worksite.
        for(var step:p.steps)b.workTop=Math.max(b.workTop,step.position().getY());
        for(int n:t.getIntArray("Phases"))b.phases.add(n);for(int n:t.getIntArray("Rows"))b.rows.add(n);
        b.beams.addAll(p.bridgeBeams);b.anchors.addAll(p.bridgeAnchors);b.deck.addAll(p.bridgeDeck);b.rails.addAll(p.bridgeRails);b.walk.addAll(p.accessSurfaces);
        b.excavation.load(t,p.steps.size());b.admitted.or(BitSet.valueOf(t.getLongArray("Admitted")));b.frontier=t.getInt("Frontier");b.phase=t.getInt("Phase");b.ready=true;b.sequence=new BridgeConstructionSequence(b);return b;}
    public void refresh(TerrainProject p){
        int progress=p.finished.cardinality();if(cachedProgress==progress && frontier>=p.cursor)return;cachedProgress=progress;
        frontier=sequence.next(this,p.finished,p.cursor);phase=frontier>=phases.size()?3:phases.get(frontier);
    }
    public boolean current(TerrainProject p,int i){refresh(p);return sequence.forAction(i)!=null && sequence.forAction(i)==sequence.forAction(frontier);}
    private static boolean transferable(TerrainProject p){
        return p.regionOwner==null && !p.bridge && (p.publicGround || p.road || p.roadReclaim);
    }
    private String orderConflict(SettlementRecord s){
        // Inspect every owner: the primary cell index can hide a formal/region order.
        for(var at:surveyed.keySet()){
            for(var old:s.terrain().projectsAt(at))if(!old.cancelled
                    && old.indices(at).stream().anyMatch(i->!old.abandoned.get(i)
                    && (!transferable(old) || bearing.contains(at) && !old.finished.get(i)))){
                conflict=at;
                return "正式建筑或独立工程占用："+old.name+" @ "+at.toShortString();
            }
        }
        return "";
    }
    private void transferPublicTargets(SettlementRecord s){
        var affected=new LinkedHashSet<TerrainProject>();
        for(var at:surveyed.keySet())if(!bearing.contains(at))
            for(var old:s.terrain().projectsAt(at))if(!old.cancelled && transferable(old)){
                for(int i:old.indices(at))if(!old.abandoned.get(i)){
                    // Only actual completed fills carry payment evidence. No blocks or cargo move here.
                    if(old.steps.get(i).fill() && old.finished.get(i))old.retiredPaid.set(i);
                    old.abandon(i);
                }
                old.groundSurfaces.remove(at);affected.add(old);s.terrain().cells.remove(at,old.id);
            }
        for(var old:affected){old.connectionWarning="重叠位置已转交玩家桥梁，范围外工程继续";s.terrain().index(old);}
    }
    public static BlueprintRecord publish(ServerLevel l,SettlementRecord s,PlayerBridgePlan plan){
        if(!s.construction.clear())throw new IllegalStateException(s.construction.issue());
        if(!plan.ready || !plan.problem.isEmpty())throw new IllegalStateException("Bridge survey incomplete");
        if(plan.surveyed.isEmpty())throw new IllegalStateException("桥梁勘察已失效，请重新框选");
        for(var entry:plan.surveyed.entrySet()){
            var at=entry.getKey();
            var reason=plan.obstruction(l,s,at);
            if(reason.isEmpty() && !l.getBlockState(at).equals(entry.getValue()))
                reason=plan.bearing.contains(at)?"桥墩承重面已改变":"勘察后桥面或施工净空已改变";
            if(!reason.isEmpty()){
                plan.fail(reason,at);
                throw new IllegalStateException(plan.problem);
            }
        }
        var error=plan.orderConflict(s);if(!error.isEmpty())throw new IllegalStateException(error);
        var anchor=plan.at(plan.minRow(),plan.sideMin+plan.width/2,plan.surface-2);var marker=anchor.above(96);while(s.blueprintAt(marker)!=null)marker=marker.above();
        var b=BlueprintRecord.create(BuildingType.HOUSE,anchor,marker,Direction.NORTH,s.ownerId(),false,1,Map.of());
        var supplies=b.materials();
        var missing=com.hkin.exiledsettlement.building.ConstructionOrder.withdraw(l,s,plan.requirements(),supplies);
        if (!missing.isEmpty()) throw new IllegalStateException("仓库建材不足，未登记桥梁："+com.hkin.exiledsettlement.blueprint.CivilMaterials.describe(missing));
        plan.transferPublicTargets(s);
        plan.surveyed.clear();
        plan.bearing.clear();
        var p=new TerrainProject(b.id(),plan.buildingModel?"玩家桥梁：桥面与自动支撑柱":"玩家桥梁：单岸连续施工",anchor,plan.steps);p.bridge=true;p.explicit=true;p.playerBridge=plan;
        p.bridgeBeams.addAll(plan.beams);p.bridgeAnchors.addAll(plan.anchors);p.bridgeDeck.addAll(plan.deck);p.bridgeRails.addAll(plan.rails);p.accessSurfaces.addAll(plan.walk);
        b.materials().markOrdered();
        b.withTerrainProject(p);s.publishConstruction(b);s.terrain().index(p);
        com.hkin.exiledsettlement.terrain.PublicGroundService.requestReview(s);
        SettlementSavedData.get(l).touch();return b;
    }
}
