package com.hkin.exiledsettlement.terrain;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;
/** Frozen test31 metadata encoder, independent of the production field writer. */
final class Metadata031Oracle {
 static CompoundTag save(TerrainProject p){
        // Optional fields preserve the existing public-project save format.
        var t=new CompoundTag();t.putUUID("Id",p.id);t.putString("Name",p.name);t.putLong("Anchor",p.anchor.asLong());
        if(p.regionOwner!=null)t.putUUID("RegionOwner",p.regionOwner);
        if(p.playerBridge!=null)t.put("PlayerBridge",p.playerBridge.save());
        t.putBoolean("PitFill",p.pitFill);t.putBoolean("Bridge",p.bridge);t.putBoolean("AreaClearance",p.areaClearance);t.putBoolean("EntranceAccess",p.entranceAccess);t.putInt("BridgeReviewCursor",p.bridgeReviewCursor);
        t.putLongArray("BridgeBeams",p.bridgeBeams.stream().mapToLong(BlockPos::asLong).toArray());t.putLongArray("BridgeAnchors",p.bridgeAnchors.stream().mapToLong(BlockPos::asLong).toArray());
        t.putLongArray("BridgeDeck",p.bridgeDeck.stream().mapToLong(BlockPos::asLong).toArray());t.putLongArray("BridgeRails",p.bridgeRails.stream().mapToLong(BlockPos::asLong).toArray());
        t.putLongArray("BridgeOpenFaces",p.bridgeOpenFaces.stream().mapToLong(BlockPos::asLong).toArray());
        if(p.escapeFor!=null)t.putLong("EscapeFor",p.escapeFor.asLong());if(p.escapingCitizen!=null)t.putUUID("EscapingCitizen",p.escapingCitizen);
        t.putInt("PublicGroundVersion",p.publicGroundVersion);t.putBoolean("HeightSuperseded",p.heightSuperseded);
        t.putBoolean("PublicGround",p.publicGround);t.putBoolean("RoadReclaim",p.roadReclaim);t.putLongArray("AccessSurfaces",p.accessSurfaces.stream().mapToLong(BlockPos::asLong).toArray());
        t.putInt("Version",4);t.putInt("LayoutVersion",p.layoutVersion);t.putInt("StairLayoutVersion",p.stairLayoutVersion);t.putString("ConnectionWarning",p.connectionWarning);t.putLongArray("Finished",p.finished.toLongArray());t.putInt("WorkCursor",p.workCursor);t.putInt("Cursor",p.cursor);t.putBoolean("Cancelled",p.cancelled);t.putBoolean("Completed",p.completed);t.putBoolean("Explicit",p.explicit);t.putBoolean("Road",p.road);
        // Preserve every ordered step and actual paid material, but store each
        // repeated block state once. Vanilla save snapshots deep-copy NBT; two
        // nested block-state compounds per step made long histories exhaust
        // the heap even though only a small frontier was still being worked.
        t.putLongArray("Abandoned",p.abandoned.toLongArray());t.putLongArray("RetiredPaid",p.retiredPaid.toLongArray());
        var deps=new ListTag();for(var d:p.dependencies){var a=new CompoundTag();a.putUUID("Id",d);deps.add(a);}t.put("Dependencies",deps);return t;

 }
}
