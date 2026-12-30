package com.hkin.exiledsettlement.terrain;
import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.citizen.WorkTaskService;
import com.hkin.exiledsettlement.citizen.WorkerAccessService;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import java.util.*;
import java.util.function.Predicate;
/** Public grading retains its unfinished layer. Other tasks share their physically ready layer. */
public final class TerrainLayerService {
 private record Group(UUID mother,boolean reclaim,long area,boolean ground) {
  Group(UUID mother,boolean reclaim,long area){this(mother,reclaim,area,false);}
 }
 private record Layer(int phase,int y) implements Comparable<Layer>{public int compareTo(Layer b){int p=Integer.compare(phase,b.phase);return p!=0?p:Integer.compare(y,b.y);}}
 private static final Map<SettlementRecord,Snapshot> CACHE=new WeakHashMap<>();
 private record Ready(BlueprintRecord site,int index,Layer layer) {
  BlockPos at(){return site.terrainProject().steps.get(index).position();}
  boolean finished(){var p=site.terrainProject();return site.cancellationQueued() || p.cancelled || p.completed || index<p.cursor || p.finished.get(index);}
 }
 private record Snapshot(long tick,long publication,Map<Group,Layer> layers,Map<Group,BlockPos> targets,Map<Group,PriorityQueue<Ready>> ready){}
 private static Layer current(Snapshot view,Group group){
  var queue=view.ready.get(group);if(queue==null)return null;
  while(!queue.isEmpty() && queue.peek().finished())queue.remove();
  if(queue.isEmpty()){view.layers.remove(group);view.targets.remove(group);return null;}
  var first=queue.peek();view.layers.put(group,first.layer());view.targets.put(group,first.at());return first.layer();
 }
 private static boolean applies(TerrainProject p){return p!=null && !p.bridge && p.escapeFor==null;}
 public static boolean automaticGround(SettlementRecord s, BlueprintRecord b, BlockPos at){
  var p=b==null?null:b.terrainProject();
  return at!=null && PublicWorkAreas.embankment(p) && !p.road && p.playerBridge==null
          && p.regionOwner==null && !p.entranceAccess && p.escapingCitizen==null && p.dependencies.stream().allMatch(s.id()::equals)
          && b.assignmentMode()==com.hkin.exiledsettlement.building.WorksiteAssignmentMode.AUTO
          && PublicWorkAreas.applies(s,b) && PublicWorkAreas.approach(s,p,at)==null;
 }
 private static Group group(SettlementRecord s,BlueprintRecord b,BlockPos at){
  var p=b.terrainProject();
  if(automaticGround(s,b,at))return new Group(s.id(),false,PublicWorkAreas.area(at),true);
  // A finished home's registered doorway is a separate excavation. Keep its own
  // top-down layers together while road grading continues outside the doorway.
  if(p.road && p.entranceAccess && !p.roadReclaim && !p.publicGround && p.dependencies.stream()
          .map(s::building).anyMatch(home->home!=null && home.active() && home.operational() && home.type().isHouse()))
   return new Group(b.id(),false,Long.MIN_VALUE);
  UUID mother=WorkTaskService.mother(s,b,at);
  if(mother.equals(b.id())){
   if(p.road)mother=s.autoRoads().routes.values().stream().filter(r->p.dependencies.contains(r.id))
           .map(r->r.id).sorted().findFirst().orElse(b.id());
   else if(p.publicGround)mother=s.id();
   else if(!p.dependencies.isEmpty())mother=p.dependencies.stream().sorted().findFirst().orElse(b.id());
  }
  // Bridge approaches must finish reachable columns up to the walking surface.
  // A shared bottom layer across the whole water gap strands the builder before
  // any column can become a dry extension of the current work front.
  boolean bridgeApproach=PublicWorkAreas.approach(s,p,at)!=null;
      if(p.pitFill)return new Group(b.id(),false,Long.MIN_VALUE);
  return new Group(mother,p.roadReclaim,bridgeApproach?BlockPos.asLong(at.getX(),0,at.getZ()):PublicWorkAreas.applies(s,b)?PublicWorkAreas.area(at):Long.MIN_VALUE);
 }
 private static Layer layer(TerrainProject.Step step){return new Layer(step.fill()?1:0,step.fill()?step.position().getY():-step.position().getY());}
 private static Snapshot retained(ServerLevel l,SettlementRecord s){
  var view=CACHE.get(s);if(view==null)return null;
  long age=l.getGameTime()-view.tick;
  return age>=0 && age<20 && view.publication==s.terrain().groundPublication?view:null;
 }
 private static Snapshot snapshot(ServerLevel l,SettlementRecord s){
  var old=retained(l,s);if(old!=null)return old;
  var layers=new HashMap<Group,Layer>();var targets=new HashMap<Group,BlockPos>();
  var ready=new HashMap<Group,PriorityQueue<Ready>>();
  var selection=new TerrainService.Selection(l,s);
  var order=Comparator.comparing(Ready::layer).thenComparingDouble(v->v.at().distSqr(s.corePosition()));
  for(var b:s.blueprints())if(!b.cancellationQueued() && applies(b.terrainProject()) && TerrainService.allowed(s,b)){
   // Reconcile the physical state first (including obsolete rails and existing ground).
   // A claim, protection veto, missing support or failed return route must not erase
   // an unfinished public layer. A direct replacement is one paid fill, not a cut.
   var physical=selection.raw(b,Set.of());
   var project=b.terrainProject();
   if(PublicWorkAreas.embankment(project) && !project.road){
    for(int i=project.cursor;i<project.steps.size();i++){
     if(project.finished.get(i))continue;
     var step=project.steps.get(i);
     var g=group(s,b,step.position());
     if(!g.ground || !step.fill() && l.hasChunkAt(step.position()) && FoundationPlacement.coveredDig(l,project,step))continue;
     ready.computeIfAbsent(g,ignored->new PriorityQueue<>(order)).add(new Ready(b,i,layer(step)));
    }
   }
   for(var work:physical){
    var step=b.terrainProject().steps.get(-work.index()-1);var g=group(s,b,step.position());var key=layer(step);
    if(g.ground)continue;
    ready.computeIfAbsent(g,ignored->new PriorityQueue<>(order)).add(new Ready(b,-work.index()-1,key));
   }
  }
  var next=new Snapshot(l.getGameTime(),s.terrain().groundPublication,layers,targets,ready);CACHE.put(s,next);return next;
 }
 /** The old carrier may already have closed. Its last cell still identifies the work area. */
 public record GroundCell(BlueprintRecord site,BlockPos at,boolean fill){}
 public static List<GroundCell> groundLayer(ServerLevel l,SettlementRecord s,BlockPos at){
  var view=snapshot(l,s);
  var g=new Group(s.id(),false,PublicWorkAreas.area(at),true);
  var active=current(view,g);
  if(active==null)return List.of();
  var out=new ArrayList<GroundCell>();
  for(var cell:view.ready.get(g))if(cell.layer.equals(active) && !cell.finished() && s.blueprint(cell.site.id())==cell.site)
   out.add(new GroundCell(cell.site,cell.at(),active.phase==1));
  return out;
 }
 public static boolean allowed(ServerLevel l,SettlementRecord s,BlueprintRecord b,TerrainProject.Step step){
  if(!applies(b.terrainProject()))return true;
  if(com.hkin.exiledsettlement.citizen.RescueAccess.holding(l,s,b,step.position()))return false;
  if(WorkerAccessService.accessFill(s,b,step)
          || com.hkin.exiledsettlement.citizen.RescueAccess.support(l,s,b,step))return true;
  // An occupied, claimed, protected or unloaded bottom cell still owns its layer.
  // The generic snapshot contains only physically ready cells and cannot enforce this.
  var wet=b.terrainProject().wetPit;
  if(wet!=null && wet.owns(step.position()))return wet.current(step.position());
  if(b.terrainProject().pitFill)return !step.fill()
          || step.position().getY()==TerrainService.pitFillLayer(l,b.terrainProject());
  return matchesLayer(snapshot(l,s),s,b,step);
 }
 private static boolean matchesLayer(Snapshot view,SettlementRecord s,BlueprintRecord b,TerrainProject.Step step){
  var g=group(s,b,step.position());
  var current=current(view,g);return current==null ? !g.ground : layer(step).equals(current);
 }
 /** Called after pendingRaw, consumed and discarded within one filter. Rebuilding the terrain
  * snapshot and advancing a pit frontier can run physical checks, so keep their live lookup. */
 static Predicate<TerrainProject.Step> pendingLayers(ServerLevel l,SettlementRecord s,BlueprintRecord b){
  var project=b.terrainProject();
  if(!applies(project))return step->true;
  var view=retained(l,s);
  if(view==null || project.pitFill)return step->allowed(l,s,b,step);
  return new Predicate<>(){
   private Set<BlockPos> fills;
   @Override public boolean test(TerrainProject.Step step){
    if(step.fill()){
     if(fills==null)fills=WorkerAccessService.accessFillPositions(s,b);
     if(fills.contains(step.position()) || com.hkin.exiledsettlement.citizen.RescueAccess.support(l,s,b,step))return true;
    }
    return matchesLayer(view,s,b,step);
   }
  };
 }
 public static void invalidate(SettlementRecord s){CACHE.remove(s);}
 public static com.google.gson.JsonArray observation(ServerLevel l,SettlementRecord s){
  var view=snapshot(l,s);var out=new com.google.gson.JsonArray();
  for(var group:view.ready.keySet())current(view,group);
  for(var entry:view.layers.entrySet()){
   var j=new com.google.gson.JsonObject();j.addProperty("mother",entry.getKey().mother().toString());j.addProperty("area",entry.getKey().area());
   j.addProperty("fill",entry.getValue().phase()==1);j.addProperty("y",entry.getValue().phase()==1?entry.getValue().y():-entry.getValue().y());
   j.addProperty("target",view.targets.get(entry.getKey()).toShortString());out.add(j);
  }
  return out;
 }
}
