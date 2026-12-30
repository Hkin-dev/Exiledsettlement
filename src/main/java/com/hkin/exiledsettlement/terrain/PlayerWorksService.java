package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.decoration.*;
import com.hkin.exiledsettlement.network.*;
import com.hkin.exiledsettlement.road.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.server.level.*;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.*;
import net.neoforged.neoforge.network.PacketDistributor;
import java.util.*;

/** Player intent -> bounded read-only survey -> saved real resident work. Walls auto-submit after the finishing action. */
public final class PlayerWorksService {
    private static final Map<UUID,Selection> SELECTIONS=new HashMap<>();
    private static final class Selection {
        final UUID settlement,token=UUID.randomUUID(); final String mode; final ServerLevel level;
        final long expires; BlockPos first,second,min,max; long cursor,total; int excluded;
        com.hkin.exiledsettlement.fortification.FortificationPlan fortification;
        com.hkin.exiledsettlement.fortification.FortificationRoutePlan wallRoute;
        List<BlockPos> wallCells,wallCuts,wallSupports,wallShoulders,wallGroundConflicts; int previewCursor,confirmationCursor,supportCursor;
        boolean confirming; List<BlueprintPlacement> confirmationCells;
        final Map<BlockPos,net.minecraft.world.level.block.state.BlockState> confirmationClearances=new LinkedHashMap<>();
        boolean ready; AutoRoadState.Route bridge; PlayerBridgePlan plan; PitFillPlan fill;
        final List<TerrainProject.Step> steps=new ArrayList<>();
        final Set<String> modules=new LinkedHashSet<>();
        Selection(ServerPlayer player,SettlementRecord s,String mode){this(player.serverLevel(),s,mode);}
        Selection(ServerLevel level,SettlementRecord s,String mode){this.settlement=s.id();this.level=level;this.mode=mode;expires=level.getGameTime()+6000;}
    }
    public static void begin(ServerPlayer player,SettlementRecord s,String mode){
        if((!Set.of("bridge","clear_plants","clear_modules","clear_blocks","fill_pits").contains(mode) && !com.hkin.exiledsettlement.fortification.FortificationPlan.mode(mode)) || !s.active() || !s.isMember(player.getUUID()))return;
        PlacementSessionService.cancel(player,false);
        SELECTIONS.put(player.getUUID(),new Selection(player,s,mode));
        PacketDistributor.sendToPlayer(player,new WorksSelectionPayload(s.corePosition(),mode,s.boundaryRadiusChunks()));
    }
    public static boolean active(ServerPlayer player){return SELECTIONS.containsKey(player.getUUID());}
    public static void cancel(ServerPlayer player){SELECTIONS.remove(player.getUUID());}
    public static void select(ServerPlayer player,BlockPos first,BlockPos second){
        var job=SELECTIONS.get(player.getUUID());if(job==null)return;
        var s=job.level==player.level()?SettlementSavedData.get(job.level).findById(job.settlement).orElse(null):null;
        if(s==null || !s.active() || !s.isMember(player.getUUID()) || !s.contains(player.blockPosition())
                || !s.contains(first) || !s.contains(second) || job.level.getGameTime()>job.expires){cancel(player);return;}
        // A new selection invalidates the previous confirmation token.
        job=new Selection(player,s,job.mode);SELECTIONS.put(player.getUUID(),job);
        job.first=first.immutable();job.second=second.immutable();
        if(job.mode.equals("fill_pits")){job.fill=new PitFillPlan(first,second);message(player,"正在勘察坑洞，首点地面为填筑高度；尚未安排施工");return;}
        if(com.hkin.exiledsettlement.fortification.FortificationPlan.mode(job.mode)){job.fortification=new com.hkin.exiledsettlement.fortification.FortificationPlan(job.mode,first,second);message(player,"正在勘察墙基、门洞和道路冲突，尚未安排施工");return;}
        int height=job.mode.equals("clear_plants")?16:8;
        job.min=new BlockPos(Math.min(first.getX(),second.getX()),Math.min(first.getY(),second.getY())+1,Math.min(first.getZ(),second.getZ()));
        job.max=new BlockPos(Math.max(first.getX(),second.getX()),Math.min(job.level.getMaxBuildHeight()-1,Math.max(first.getY(),second.getY())+height),Math.max(first.getZ(),second.getZ()));
        job.total=(long)(job.max.getX()-job.min.getX()+1)*(job.max.getZ()-job.min.getZ()+1)*(job.max.getY()-job.min.getY()+1);
        if(job.mode.equals("bridge")){
            message(player,"请使用矩形桥梁规划窗口确认桥面范围、方向和高度");cancel(player);return;
        }
        message(player,"正在分片勘察所选区域，完成后显示确认窗口；尚未安排施工");
    }
    public static void selectBridge(ServerPlayer player,PlanBridgePayload request){
        var old=SELECTIONS.get(player.getUUID());
        if(old==null){endSession(player,"桥梁规划已结束，请从公共工程重新进入");return;}
        if(!old.mode.equals("bridge"))return;
        var s=SettlementSavedData.get(old.level).findById(old.settlement).orElse(null);
        if(old.level!=player.level() || old.level.getGameTime()>old.expires || s==null || !s.active()
                || !s.isMember(player.getUUID()) || !s.contains(player.blockPosition())){
            endSession(player,"桥梁规划已过期，或已离开有施工权限的聚落");return;
        }
        if(!s.contains(request.first()) || !s.contains(request.second())){
            endSession(player,"桥梁选区超出领地，请在聚落内重新框选");return;
        }
        var j=new Selection(player,s,"bridge");j.first=request.first();j.second=request.second();
        j.plan=new PlayerBridgePlan(j.first,j.second,request.alongX(),request.surface()==Integer.MIN_VALUE?Integer.MIN_VALUE:Math.clamp(request.surface(),old.level.getMinBuildHeight()+3,old.level.getMaxBuildHeight()-5));
        SELECTIONS.put(player.getUUID(),j);message(player,"正在勘察所选桥面并规划下方支撑柱，尚未发布施工任务");
    }
    public static void selectFortification(ServerPlayer player,com.hkin.exiledsettlement.fortification.FortificationLayout layout){
        var old=SELECTIONS.get(player.getUUID());
        if(old==null){endSession(player,"城防规划会话已结束，请从城防菜单重新进入");return;}
        if(!com.hkin.exiledsettlement.fortification.FortificationPlan.mode(old.mode))return;
        if(old.level!=player.level()){endSession(player,"维度已变化，请重新进入城防规划");return;}
        var s=SettlementSavedData.get(old.level).findById(old.settlement).orElse(null);
        if(s==null || !s.active() || !s.isMember(player.getUUID()) || !s.contains(player.blockPosition()) || old.level.getGameTime()>old.expires){endSession(player,"城防规划已过期或当前没有施工权限，请重新进入");return;}
        if(!com.hkin.exiledsettlement.fortification.FortificationPlan.mode(layout.mode())
                || !layout.mode().equals(old.mode)){rejectWallRequest(player,s,old,"类型与当前规划不一致，请重新选择城防类型");return;}
        var points=new ArrayList<BlockPos>(layout.nodes());points.addAll(layout.stairs());layout.gates().forEach(g->points.add(g.position()));
        if(layout.nodes().size()<2 || points.stream().anyMatch(p->!s.contains(p)||!old.level.hasChunkAt(p)||old.level.isOutsideBuildHeight(p))){
            rejectWallRequest(player,s,old,"墙线至少需要两点，所有节点须位于已加载领地内");return;
        }
        try{layout=com.hkin.exiledsettlement.fortification.FortificationConnections.resolve(s,layout);}
        catch(IllegalArgumentException conflict){rejectWallRequest(player,s,old,conflict.getMessage());return;}
        var j=new Selection(player,s,old.mode);j.first=layout.nodes().getFirst();j.second=layout.nodes().getLast();
        j.wallRoute=new com.hkin.exiledsettlement.fortification.FortificationRoutePlan(layout);
        SELECTIONS.put(player.getUUID(),j);message(player,"正在分段勘察墙基、转角与门口通路，通过后自动登记施工");
    }
    private static void endSession(ServerPlayer player,String reason){
        cancel(player);PacketDistributor.sendToPlayer(player,new ClearPlacementPayload());message(player,reason);
    }
    private static void rejectWallRequest(ServerPlayer player,SettlementRecord s,Selection old,String reason){
        var j=new Selection(player,s,old.mode);SELECTIONS.put(player.getUUID(),j);
        PacketDistributor.sendToPlayer(player,new BridgePreviewPayload(j.token,true,true,1,List.of(),List.of(),List.of(),List.of(),0));
        PacketDistributor.sendToPlayer(player,new WorksPreviewPayload(j.token,reason,false));
    }
    private static void wallPreview(ServerPlayer player,Selection j,SettlementRecord s){
        var f=j.wallRoute;
        if(!f.problem.isEmpty()){
            PacketDistributor.sendToPlayer(player,new BridgePreviewPayload(j.token,true,true,1,List.of(),List.of(),List.of(),List.of(),0));
            PacketDistributor.sendToPlayer(player,new WorksPreviewPayload(j.token,f.description(),false));j.first=null;return;
        }
        if(j.wallCells==null){
            j.wallCells=f.snapshot.template().placements().stream().filter(p->p.mode().isFinalStructure()).map(BlueprintPlacement::position).toList();
            j.wallCuts=List.copyOf(f.clearances.keySet());
            var bottoms=new HashMap<Long,BlockPos>();
            for(var p:j.wallCells)bottoms.merge(BlockPos.asLong(p.getX(),0,p.getZ()),p,(a,b)->a.getY()<b.getY()?a:b);
            j.wallSupports=List.copyOf(bottoms.values());
            j.wallShoulders=com.hkin.exiledsettlement.fortification.FortificationGroundContract.shoulders(f.snapshot.template()).entrySet().stream().map(e->BlockPos.of(e.getKey()).atY(e.getValue())).toList();
            j.wallGroundConflicts=List.copyOf(com.hkin.exiledsettlement.fortification.FortificationGroundContract.conflicts(j.level,s,f.snapshot.template()).keySet());
        }
        // Preview traffic is sliced as well as terrain sampling; a long wall must not flood one tick.
        int total=Math.max(1,Math.max(Math.max(j.wallCells.size(),j.wallCuts.size()),Math.max(j.wallShoulders.size(),j.wallGroundConflicts.size())));
        for(int n=0;n<2 && j.previewCursor<total;n++,j.previewCursor+=256){
            int i=j.previewCursor;
            PacketDistributor.sendToPlayer(player,new BridgePreviewPayload(j.token,i==0,true,f.snapshot.template().type()==BuildingType.CITY_WALL?1:3,
                    j.wallCells.subList(Math.min(i,j.wallCells.size()),Math.min(i+256,j.wallCells.size())),
                    j.wallCuts.subList(Math.min(i,j.wallCuts.size()),Math.min(i+256,j.wallCuts.size())),
                    j.wallShoulders.subList(Math.min(i,j.wallShoulders.size()),Math.min(i+256,j.wallShoulders.size())),
                    j.wallGroundConflicts.subList(Math.min(i,j.wallGroundConflicts.size()),Math.min(i+256,j.wallGroundConflicts.size())),j.first.getY()));
        }
        if(j.previewCursor<total)return;
        var text=new StringBuilder(f.description());
        text.append(com.hkin.exiledsettlement.fortification.FortificationService.connectionSummary(j.level,s,f.snapshot.template()));
        text.append("\n材料（需要 / 库存）：");
        for(var e:f.snapshot.template().requirements(j.level).entrySet()){
            int available=SettlementInventoryService.warehouses(s).stream().mapToInt(w->WarehouseInventoryService.countItem(j.level,w,e.getKey())).sum();
            text.append("\n").append(e.getKey().getDescription().getString()).append(" ").append(e.getValue()).append(" / ").append(available);
        }
        text.append("\n蓝色为结构，橙色为结构清障，黄色为两侧3格墙脚地坪带；更外侧由公共整地连接。土方由公共整地另行计工施工。");
        if(!j.wallGroundConflicts.isEmpty())text.append("\n红色 ").append(j.wallGroundConflicts.size()).append("列与登记设施或固定道路冲突，请调整位置后再预览。");
        else text.append("\n勘察通过后自动登记工地，缺料可排队。");
        j.ready=j.wallGroundConflicts.isEmpty();j.first=null;PacketDistributor.sendToPlayer(player,new WorksPreviewPayload(j.token,text.toString(),j.ready));
        if(j.ready)confirm(player,j.token,true);
    }
    private static void confirmWallSlice(ServerPlayer player,Selection j,SettlementRecord s){
        var snapshot=j.wallRoute.snapshot;var work=ConstructionWorkArea.template(snapshot.template());
        if(j.confirmationCursor==0&&!com.hkin.exiledsettlement.fortification.FortificationGroundContract.conflicts(j.level,s,snapshot.template()).isEmpty()){
            rejectWallConfirmation(player,j,"墙脚过渡的设施或道路占用发生变化，请重新预览");return;
        }
        for(int n=0;n<128 && j.confirmationCursor<j.confirmationCells.size();n++,j.confirmationCursor++){
            String error=BlueprintService.validateCustomCell(j.level,s,work,j.confirmationCells.get(j.confirmationCursor),j.confirmationClearances);
            if(!error.isEmpty()){rejectWallConfirmation(player,j,"地形或占用发生变化："+error);return;}
        }
        if(j.confirmationCursor<j.confirmationCells.size())return;
        for(int n=0;n<128 && j.supportCursor<j.wallSupports.size();n++,j.supportCursor++){
            var below=j.wallSupports.get(j.supportCursor).below();
            if(!j.level.hasChunkAt(below)||!FarmEarthworkPlan.support(j.level,below)){
                rejectWallConfirmation(player,j,"墙基支撑发生变化，请重新勘察："+below.toShortString());return;
            }
        }
        if(j.supportCursor<j.wallSupports.size())return;
        var result=BlueprintService.placeCustomValidated(j.level,player.getUUID(),snapshot,player,j.confirmationClearances);
        if(result.success()){
            cancel(player);PacketDistributor.sendToPlayer(player,new ClearPlacementPayload());
            message(player,"城防建材已备齐，施工期间城门保持开放。");
        }else if ("MATERIALS_MISSING".equals(result.reason())) rejectWallConfirmation(player,j,"仓库建材不足，未登记城墙。");
        else rejectWallConfirmation(player,j,"占用发生变化："+result.reason()+"，请调整后重新勘察");
    }
    private static void rejectWallConfirmation(ServerPlayer player,Selection j,String reason){
        j.confirming=false;j.ready=false;j.first=null;
        PacketDistributor.sendToPlayer(player,new WorksPreviewPayload(j.token,reason,false));
    }
    private static void bridgePreview(ServerPlayer player,Selection j,SettlementRecord s){
        var p=j.plan;var rows=p.deck.stream().filter(at->(p.alongX?at.getZ():at.getX())==p.sideMin).toList();
        var cuts=p.steps.stream().filter(v->!v.fill()).map(TerrainProject.Step::position).distinct().toList();
        var supports=List.copyOf(p.anchors);
        var advice=BridgeRoadConnections.advice(j.level,s,p);
        for(int offset=0;offset<Math.max(1,Math.max(supports.size(),Math.max(rows.size(),cuts.size())));offset+=256)
            PacketDistributor.sendToPlayer(player,new BridgePreviewPayload(j.token,offset==0,p.alongX,p.width,rows.subList(Math.min(offset,rows.size()),Math.min(offset+256,rows.size())),cuts.subList(Math.min(offset,cuts.size()),Math.min(offset+256,cuts.size())),supports.subList(Math.min(offset,supports.size()),Math.min(offset+256,supports.size())),p.conflict==null || offset>0?List.of():List.of(p.conflict),p.surface,advice.standingY()));
        var text=new StringBuilder();
        if(!p.problem.isEmpty()){
            text.append("无法施工：").append(p.problem).append("\n").append(p.description());
            com.hkin.exiledsettlement.ExiledSettlementMod.LOGGER.info("PLAYER_BRIDGE_PREVIEW_REJECTED first={} second={} surface={} reason={}",p.first,p.second,p.surface,p.problem);
        }
        else {
            var price=p.requirements();
            var missing=com.hkin.exiledsettlement.building.ConstructionOrder.withdraw(j.level,s,price,null);
            var warning=advice.warning();
            if(!warning.isEmpty())text.append("接路风险　").append(warning).append("。可调整选区或只建桥身。\n");
            var landing=BridgeRoadConnections.landingWork(j.level,s,p);
            if(!landing.isEmpty())text.append(landing).append("\n");
            text.append(p.description()).append("\n主体材料 ").append(com.hkin.exiledsettlement.blueprint.CivilMaterials.describe(price))
                .append("\n已有木板可抵扣。").append(missing.isEmpty()?"仓库可支付桥身。":"暂缺 "+com.hkin.exiledsettlement.blueprint.CivilMaterials.describe(missing)+"，补齐后可重新核算。")
                .append("\n清理 ").append(cuts.size()).append(" 格。橙色为清理，蓝色为桥面与梁，黄色为自动支撑柱。");
            j.ready=missing.isEmpty();
            if(!j.ready)j.first=null;
        }
        PacketDistributor.sendToPlayer(player,new WorksPreviewPayload(j.token,text.toString(),j.ready && p.ready && p.problem.isEmpty()));
    }
    private static String surveyBridge(Selection j,SettlementRecord s){
        var a=j.first;var b=j.second;
        if(a.getX()!=b.getX() && a.getZ()!=b.getZ())return "桥梁两岸端点须沿同一条直线，请重新选择";
        if(a.equals(b) || Math.abs(a.getY()-b.getY())>1)return "请选择两个高差不超过一格的实际岸面；更大高差先规划岸边道路";
        if(!FarmEarthworkPlan.support(j.level,a) || !FarmEarthworkPlan.support(j.level,b))return "桥梁端点必须是两岸真实支撑面";
        int length=Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
        int dx=Integer.signum(b.getX()-a.getX()),dz=Integer.signum(b.getZ()-a.getZ()),deckY=Math.max(a.getY(),b.getY())+1;
        var line=new ArrayList<BlockPos>();var cells=new LinkedHashSet<BlockPos>();boolean water=false;
        for(int i=0;i<=length;i++){
            int y=i==0?a.getY():i==length?b.getY():deckY;
            var p=new BlockPos(a.getX()+dx*i,y,a.getZ()+dz*i);line.add(p);
            for(int side=-1;side<=1;side++){
                var q=p.offset(dz*side,0,dx*side);
                if(!s.contains(q) || !j.level.hasChunkAt(q) || !RoadEarthworkService.permitted(j.level,s,q))return "桥梁走廊有未加载、保护或已有设施位置："+q.toShortString();
                if(i>0 && i<length && !BridgeService.candidate(j.level,s,q))return "桥跨需要连续水面和净空，受阻位置："+q.toShortString();
                water|=BridgeService.waterSpan(j.level,q);cells.add(q);
            }
        }
        if(!water)return "两岸之间没有适合架桥的水面，请改用道路规划";
        j.bridge=new AutoRoadState.Route(UUID.randomUUID(),b,List.copyOf(cells));
        j.bridge.centerline=List.copyOf(line);j.bridge.width=3;j.bridge.manualBridge=true;j.bridge.areaOptimized=true;
        return "";
    }
    public static OperationResult<AutoRoadState.Route> previewBridge(ServerLevel level,SettlementRecord s,BlockPos first,BlockPos second){
        var job=new Selection(level,s,"bridge");job.first=first;job.second=second;
        String error=surveyBridge(job,s);return error.isEmpty()?OperationResult.success(job.bridge):OperationResult.failure(error);
    }
    public static void tick(ServerLevel level){
        int budget=512;
        long wallDeadline=System.nanoTime()+2_000_000L;
        for(var entry:List.copyOf(SELECTIONS.entrySet())){
            var j=entry.getValue();if(j.level!=level)continue;
            var player=level.getServer().getPlayerList().getPlayer(entry.getKey());
            if(player==null || player.level()!=level || level.getGameTime()>j.expires){
                SELECTIONS.remove(entry.getKey());
                if(player!=null && j.mode.equals("bridge")){
                    PacketDistributor.sendToPlayer(player,new ClearPlacementPayload());
                    message(player,"桥梁规划已过期或维度已变化，请重新进入");
                }
                if(player!=null && j.wallRoute!=null){PacketDistributor.sendToPlayer(player,new ClearPlacementPayload());message(player,"城防规划已过期或维度已变化，请重新进入");}
                continue;
            }
            var s=SettlementSavedData.get(level).findById(j.settlement).orElse(null);
            if(s==null || !s.active() || !s.isMember(player.getUUID())){
                if(j.wallRoute!=null || j.mode.equals("bridge"))endSession(player,"聚落已停用或施工权限已变化");else cancel(player);continue;
            }
            if(j.confirming){
                if(!s.contains(player.blockPosition())){endSession(player,"已离开聚落，城防施工登记已取消");continue;}
                if(budget<128)break;confirmWallSlice(player,j,s);budget-=128;continue;
            }
            if(j.first==null || j.ready)continue;
            if(j.wallRoute!=null){
                if(budget<128 || System.nanoTime()>=wallDeadline)break;
                var f=j.wallRoute;if(f.snapshot==null && f.problem.isEmpty())f.survey(level,s,128);
                if(f.snapshot!=null || !f.problem.isEmpty())wallPreview(player,j,s);
                budget-=128;continue;
            }
            if(j.fortification!=null){
                var f=j.fortification;f.survey(level,s,8);
                if(f.snapshot!=null || !f.problem.isEmpty()){
                    j.ready=f.snapshot!=null;
                    if(j.ready){
                        var cells=f.snapshot.template().placements().stream().filter(p->p.mode().isFinalStructure()).map(BlueprintPlacement::position).toList();
                        var cuts=List.copyOf(f.clearances.keySet());
                        for(int i=0;i<Math.max(cells.size(),cuts.size());i+=256)
                            PacketDistributor.sendToPlayer(player,new BridgePreviewPayload(j.token,i==0,f.alongX,f.depth,cells.subList(Math.min(i,cells.size()),Math.min(i+256,cells.size())),cuts.subList(Math.min(i,cuts.size()),Math.min(i+256,cuts.size())),List.of(),List.of(),f.first.getY()));
                    }
                    var text=new StringBuilder(f.description());
                    if(j.ready)for(var e:f.snapshot.template().requirements(level).entrySet()){
                        int available=SettlementInventoryService.warehouses(s).stream().mapToInt(w->WarehouseInventoryService.countItem(level,w,e.getKey())).sum();
                        text.append("\n").append(e.getKey().getDescription().getString()).append(" 需要 ").append(e.getValue()).append(" / 库存 ").append(available);
                    }
                    PacketDistributor.sendToPlayer(player,new WorksPreviewPayload(j.token,text.toString(),j.ready));j.first=null;
                    if(j.ready)confirm(player,j.token,true);
                }budget-=256;continue;
            }
            if(j.fill!=null){int columns=Math.min(16,budget/33);if(columns<=0)break;j.fill.survey(level,s,columns);budget-=columns*33;
                if(j.fill.ready || !j.fill.problem.isEmpty()){j.ready=j.fill.ready;PacketDistributor.sendToPlayer(player,new WorksPreviewPayload(j.token,j.fill.description(level,s),j.ready && j.fill.problem.isEmpty()));j.first=null;}continue;}
            if(j.plan!=null){j.plan.survey(level,s,32);if(j.plan.ready || !j.plan.problem.isEmpty()){j.ready=j.plan.ready;bridgePreview(player,j,s);if(!j.plan.ready)j.first=null;}continue;}
            long width=(long)j.max.getX()-j.min.getX()+1,depth=(long)j.max.getZ()-j.min.getZ()+1;
            while(budget>0 && j.cursor<j.total){
                long n=j.cursor++;budget--;
                // Top down: clearing foliage or loose structures never starts by cutting supporting ground.
                var p=new BlockPos((int)(j.min.getX()+n%width),(int)(j.max.getY()-n/(width*depth)),(int)(j.min.getZ()+n/width%depth));
                if(!level.hasChunkAt(p)){message(player,"选区有未加载位置，请靠近后重新选择："+p.toShortString());cancel(player);break;}
                var state=level.getBlockState(p);if(state.isAir())continue;
                var feature=moduleAt(s,p);
                if(j.mode.equals("clear_modules")){
                    if(feature!=null && completeModuleInside(j,feature))j.modules.add(featureKey(s,feature));
                    else j.excluded++;
                }else if(clearable(j,s,p) && pairedPartSafe(j,s,p,state)){
                    j.steps.add(new TerrainProject.Step(p,Blocks.AIR.defaultBlockState(),state));
                }else j.excluded++;
            }
            if(SELECTIONS.get(entry.getKey())==j && j.cursor>=j.total){j.ready=true;preview(player,j);}
            if(budget<=0)break;
        }
    }
    private static boolean vegetation(net.minecraft.world.level.block.state.BlockState state){
        return state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES) || state.is(BlockTags.FLOWERS)
                || state.getBlock() instanceof BushBlock && !(state.getBlock() instanceof CropBlock)
                && !(state.getBlock() instanceof StemBlock) && !(state.getBlock() instanceof AttachedStemBlock);
    }
    private static boolean clearable(Selection j,SettlementRecord s,BlockPos p){
        var state=j.level.getBlockState(p);
        return !protectedAt(s,p) && !RoadSpaceData.get(j.level).contains(p) && state.getFluidState().isEmpty()
                && state.getDestroySpeed(j.level,p)>=0 && (j.mode.equals("clear_blocks") || vegetation(state));
    }
    private static boolean pairedPartSafe(Selection j,SettlementRecord s,BlockPos p,net.minecraft.world.level.block.state.BlockState state){
        BlockPos other=null;
        if(state.getBlock() instanceof DoorBlock || state.getBlock() instanceof DoublePlantBlock)
            other=state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF)==net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER?p.above():p.below();
        else if(state.getBlock() instanceof BedBlock)
            other=p.relative(state.getValue(BedBlock.PART)==net.minecraft.world.level.block.state.properties.BedPart.FOOT?state.getValue(BedBlock.FACING):state.getValue(BedBlock.FACING).getOpposite());
        if(other==null || !j.level.getBlockState(other).is(state.getBlock()))return true;
        return other.getX()>=j.min.getX() && other.getX()<=j.max.getX() && other.getY()>=j.min.getY() && other.getY()<=j.max.getY()
                && other.getZ()>=j.min.getZ() && other.getZ()<=j.max.getZ() && clearable(j,s,other);
    }
    public static boolean protectedAt(SettlementRecord s,BlockPos p){
        return protectedAt(s,p,null);
    }
    public static boolean protectedForMineFall(net.minecraft.server.level.ServerLevel level, SettlementRecord town,
                                               BuildingRecord mine,BlockPos p){
        var step=MineExpansionService.next(mine);
        if(town.building(mine.id())!=mine || !MineExpansionService.enabled(mine) || step==null || !step.state().isAir())return true;
        var at=MineExpansionService.world(mine,step.local());
        if(at.getX()!=p.getX() || at.getZ()!=p.getZ() || p.getY()<=at.getY() || !level.hasChunkAt(p))return true;
        for(var cell=at.above();cell.getY()<=p.getY();cell=cell.above())
            if(!level.getBlockState(cell).is(net.minecraft.world.level.block.Blocks.GRAVEL))return true;
        return protectedAt(town,p,mine);
    }
    /** Only the owning mine's exact next saved excavation cell can open its own shell.
     * All existing settlement, blueprint, road, bridge and terrain protections remain identical.
     * Other buildings, including ones overlapping that cell, are never exempted. */
    public static boolean protectedForMineAdvance(SettlementRecord s,BuildingRecord mine,BlockPos p){
        var next=MineExpansionService.next(mine);
        if(s.building(mine.id())!=mine || !MineExpansionService.enabled(mine) || next==null
                || !MineExpansionService.world(mine,next.local()).equals(p)
                    && !com.hkin.exiledsettlement.building.MineWaterproofingService.preparationCell(mine,p))return true;
        return protectedAt(s,p,mine);
    }
    private static boolean protectedAt(SettlementRecord s,BlockPos p,BuildingRecord openingMine){
        if(!s.contains(p) || p.equals(s.corePosition()) || s.community().danger(p) || s.decorations().forbidden(p))return true;
        if(s.buildings().stream().anyMatch(b->b!=openingMine && b.active() && b.contains(p)))return true;
        if(s.blueprints().stream().anyMatch(b->!b.cancellationQueued() && b.terrainProject()==null && b.containsColumn(p)))return true;
        if(s.terrain().projectsAt(p).stream().anyMatch(b->!b.cancelled && !b.areaClearance))return true;
        return BridgeService.column(s,p) || s.autoRoads().routes.values().stream().anyMatch(r->!r.suppressed && r.cellInColumn(p)!=null);
    }
    private static DecorationState.Feature moduleAt(SettlementRecord s,BlockPos p){
        for(var f:s.decorations().features.values()){
            var t=BlueprintTemplates.create(f.type,f.anchor,f.facing,f.version);
            if(p.getX()>=t.minCorner().getX() && p.getX()<=t.maxCorner().getX() && p.getZ()>=t.minCorner().getZ() && p.getZ()<=t.maxCorner().getZ())return f;
        }return null;
    }
    private static String featureKey(SettlementRecord s,DecorationState.Feature f){return s.decorations().features.entrySet().stream().filter(e->e.getValue()==f).findFirst().orElseThrow().getKey();}
    private static boolean completeModuleInside(Selection j,DecorationState.Feature f){
        var t=BlueprintTemplates.create(f.type,f.anchor,f.facing,f.version);
        return t.minCorner().getX()>=j.min.getX() && t.maxCorner().getX()<=j.max.getX() && t.minCorner().getZ()>=j.min.getZ() && t.maxCorner().getZ()<=j.max.getZ();
    }
    private static void preview(ServerPlayer player,Selection j){
        String text=j.mode.equals("bridge")?"三格通行桥面，两侧护栏；共 "+j.bridge.centerline.size()+" 格长。建材由仓库统一扣除，居民从岸边逐段施工。"
            :"范围 "+j.min.toShortString()+" 至 "+j.max.toShortString()+"；清理 "+j.steps.size()+" 个方块、"+j.modules.size()+" 个完整模块；排除 "+j.excluded+" 个位置。正式建筑、道路、桥梁、农业、流体及保护区域保留。不挖平地面；居民到场清理并收集掉落。";
        PacketDistributor.sendToPlayer(player,new WorksPreviewPayload(j.token,text));
    }
    public static void confirm(ServerPlayer player,UUID token,boolean accept){
        var j=SELECTIONS.get(player.getUUID());if(j==null || !j.token.equals(token))return;
        if(j.wallRoute!=null){
            if(!accept){cancel(player);return;}
            var s=SettlementSavedData.get(j.level).findById(j.settlement).orElse(null);
            if(j.confirming || !j.ready || j.wallRoute.snapshot==null || j.level.getGameTime()>j.expires || s==null || !s.active()
                    || !s.isMember(player.getUUID()) || player.level()!=j.level || !s.contains(player.blockPosition()))return;
            String error=BlueprintService.validateProjectionReservations(s,ConstructionWorkArea.template(j.wallRoute.snapshot.template()));
            if(!error.isEmpty()){rejectWallConfirmation(player,j,error);return;}
            j.confirmationCells=ConstructionWorkArea.template(j.wallRoute.snapshot.template()).placements();
            j.confirmationCursor=0;j.supportCursor=0;j.confirmationClearances.clear();j.confirming=true;
            message(player,"正在复核占用和支撑，随后自动登记工程");return;
        }
        if(j.fortification!=null){
            if(!accept){cancel(player);return;}
            var s=SettlementSavedData.get(j.level).findById(j.settlement).orElse(null);
            if(!j.ready || j.level.getGameTime()>j.expires || s==null || !s.active() || !s.isMember(player.getUUID()) || player.level()!=j.level || !s.contains(player.blockPosition()))return;
            var result=BlueprintService.placeCustom(j.level,player.getUUID(),j.fortification.snapshot,player);
            if(result.success()){cancel(player);PacketDistributor.sendToPlayer(player,new ClearPlacementPayload());message(player,"城防建材已备齐，工人将前往工地。");}
            else if ("MATERIALS_MISSING".equals(result.reason())) { message(player,"仓库建材不足，未登记城防工程。"); cancel(player); }
            else {message(player,"地形或占用发生变化："+result.reason()+"，请重新选线");cancel(player);}
            return;
        }
        if(j.fill!=null){
            if(!accept){cancel(player);return;}
            var s=SettlementSavedData.get(j.level).findById(j.settlement).orElse(null);
            if(!j.ready || j.level.getGameTime()>j.expires || s==null || !s.active() || !s.isMember(player.getUUID()) || player.level()!=j.level || !s.contains(player.blockPosition()))return;
            try{j.fill.publish(j.level,s,player.getUUID());cancel(player);PacketDistributor.sendToPlayer(player,new ClearPlacementPayload());message(player,"已登记填坑，按库存分批扣料。撤销后保留已填部分，余料退仓。");}
            catch(IllegalStateException ex){message(player,ex.getMessage());cancel(player);}return;
        }
        if(j.plan!=null){
            if(!accept){cancel(player);return;}
            var s=SettlementSavedData.get(j.level).findById(j.settlement).orElse(null);
            if(j.level.getGameTime()>j.expires || s==null || !s.active() || !s.isMember(player.getUUID())
                    || player.level()!=j.level || !s.contains(player.blockPosition())){
                endSession(player,"桥梁规划已失效，请在聚落内重新进入");return;
            }
            if(!j.ready || !j.plan.problem.isEmpty())return;
            try{PlayerBridgePlan.publish(j.level,s,j.plan);cancel(player);PacketDistributor.sendToPlayer(player,new ClearPlacementPayload());message(player,"桥梁主体已扣仓，居民将到场施工。两端接路由公共工程安排。");}
            catch(IllegalStateException ex){j.ready=false;j.first=null;j.plan.problem=ex.getMessage();bridgePreview(player,j,s);}return;
        }
        cancel(player);if(!accept || !j.ready || player.level()!=j.level || j.level.getGameTime()>j.expires)return;
        var data=SettlementSavedData.get(j.level);var s=data.findById(j.settlement).orElse(null);
        if(s==null || !s.active() || !s.isMember(player.getUUID()) || !s.contains(player.blockPosition()))return;
        if(!j.mode.equals("bridge")){
            var steps=j.steps.stream().filter(step->!protectedAt(s,step.position())
                    && j.level.getBlockState(step.position()).equals(step.original())
                    && pairedPartSafe(j,s,step.position(),step.original())
                    && !RoadSpaceData.get(j.level).contains(step.position())).toList();
            if(!steps.isEmpty()){
                var marker=j.min.above(96);while(s.blueprintAt(marker)!=null)marker=marker.above();
                var site=s.addBlueprint(BuildingType.HOUSE,j.min,marker,Direction.NORTH,player.getUUID(),false,1,Map.of());
                var project=new TerrainProject(site.id(),"玩家区域清理",j.min,steps);project.explicit=true;project.areaClearance=true;
                site.withTerrainProject(project);s.terrain().index(project);
            }
            for(var key:j.modules){var f=s.decorations().features.get(key);if(f==null || !completeModuleInside(j,f))continue;
                f.suppressed=true;var b=s.building(f.building);if(b!=null)b.queueDemolition();
                var site=s.blueprint(f.blueprint);if(site!=null)site.queueCancellation();
            }
            message(player,"已安排区域清理："+steps.size()+" 格、"+j.modules.size()+" 个模块；可撤销附近整地停止待做任务");
        }
        data.touch();PacketDistributor.sendToPlayer(player,new ClearPlacementPayload());
    }
    private static void message(ServerPlayer player,String text){player.displayClientMessage(Component.literal(text),false);}
    private PlayerWorksService(){}
}
