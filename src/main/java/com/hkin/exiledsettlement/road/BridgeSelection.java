package com.hkin.exiledsettlement.road;

import com.hkin.exiledsettlement.blueprint.AreaSelectionPlane;
import com.hkin.exiledsettlement.citizen.TreeSurvey;
import com.hkin.exiledsettlement.network.BridgePreviewPayload;
import com.hkin.exiledsettlement.network.PlanBridgePayload;
import com.hkin.exiledsettlement.terrain.PitFillSurface;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.*;
import net.minecraft.world.phys.shapes.*;
import java.util.*;

/** Geometry and server responses for one bridge draft. No renderer or world edits. */
public final class BridgeSelection {
    public record Rectangle(BlockPos first,BlockPos opposite,boolean alongX,int length,int width) {
        public int clearWidth(){return Math.max(0,width-2);}
        public int standingY(){return first.getY()+1;}
        public PlanBridgePayload request(){return new PlanBridgePayload(first,opposite,alongX,Integer.MIN_VALUE);}
    }
    public static Rectangle rectangle(BlockPos first,BlockPos second){
        int x=Math.abs(second.getX()-first.getX())+1;
        int z=Math.abs(second.getZ()-first.getZ())+1;
        return new Rectangle(first.immutable(),second.atY(first.getY()).immutable(),x>=z,Math.max(x,z),Math.min(x,z));
    }
    /** The first pick selects the top of the clicked cell, including water.
     * Wild plants and a canopy cannot silently lift the deck above the bank. */
    public static BlockPos pick(Level level,Vec3 from,Vec3 to,Entity camera,BlockPos first){
        if(first!=null){
            var point=AreaSelectionPlane.corner(from,to,first.getY()+1);
            return point==null?null:point.atY(first.getY());
        }
        var hit=level.clip(new ClipContext(from,to,ClipContext.Block.OUTLINE,ClipContext.Fluid.WATER,camera){
            @Override public VoxelShape getBlockShape(BlockState state,BlockGetter world,BlockPos at){
                if(PitFillSurface.vegetation(state) || TreeSurvey.leaf(state)
                        || PitFillSurface.attachment(state,world,at))return Shapes.empty();
                return super.getBlockShape(state,world,at);
            }
        });
        return hit.getType()==HitResult.Type.BLOCK ? hit.getBlockPos().immutable():null;
    }
    private PlanBridgePayload request;
    private UUID token;
    private int surface,suggested;
    public boolean hasSuggestion(){return ready() && suggested!=Integer.MIN_VALUE && surface!=suggested;}
    public int suggestedHeight(){return hasSuggestion()?suggested:surface;}
    public PlanBridgePayload resurvey(){
        if(!ready())throw new IllegalStateException("No bridge quote");
        return send(new PlanBridgePayload(request.first(),request.second(),alongX(),suggestedHeight()));
    }
    private final List<BlockPos> rows=new ArrayList<>(),supports=new ArrayList<>(),cuts=new ArrayList<>(),conflicts=new ArrayList<>();
    public List<BlockPos> rows(){return Collections.unmodifiableList(rows);}
    public List<BlockPos> cuts(){return Collections.unmodifiableList(cuts);}
    public List<BlockPos> conflicts(){return Collections.unmodifiableList(conflicts);}
    public List<BlockPos> supports(){return Collections.unmodifiableList(supports);}
    public boolean matches(UUID id){return id!=null && id.equals(token);}
    public boolean active(){return request!=null;}
    public boolean ready(){return token!=null;}
    public boolean alongX(){return request.alongX();}
    public int width(){return 1+Math.abs(alongX()?request.second().getZ()-request.first().getZ()
            :request.second().getX()-request.first().getX());}
    public void reset(){
        token=null;request=null;
        rows.clear();supports.clear();cuts.clear();conflicts.clear();
    }
    public PlanBridgePayload send(PlanBridgePayload next){
        reset();
        request=next;
        surface=next.surface()==Integer.MIN_VALUE ? next.first().getY()+1:next.surface();
        return next;
    }
    public PlanBridgePayload adjust(int delta,boolean rotate,boolean firstHeight){
        if(!active())throw new IllegalStateException("No bridge draft");
        return send(new PlanBridgePayload(request.first(),request.second(),rotate!=alongX(),
                firstHeight?Integer.MIN_VALUE:surface+delta));
    }
    public void accept(BridgePreviewPayload page){
        if(!active() || page.alongX()!=alongX() || page.width()!=width())return;
        if(page.reset()){
            rows.clear();supports.clear();cuts.clear();conflicts.clear();
            token=page.token();
            if(page.surface()!=Integer.MIN_VALUE)surface=page.surface();
            suggested=page.suggestedSurface();
        }
        if(!matches(page.token()))return;
        rows.addAll(page.rows());supports.addAll(page.supports());cuts.addAll(page.cuts());conflicts.addAll(page.conflicts());
    }
}
