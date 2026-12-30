package com.hkin.exiledsettlement.client;

import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import com.hkin.exiledsettlement.client.ysm.YsmCitizenRendererBridge;
import com.hkin.exiledsettlement.compat.YsmCompatibility;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.HumanoidArmorModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.client.renderer.MultiBufferSource;
import net.neoforged.fml.ModList;
import java.io.IOException;

public final class SettlementCitizenRenderer
        extends HumanoidMobRenderer<SettlementCitizenEntity, SettlementCitizenModel> {
    private final boolean ysmAvailable;
    private static final ResourceLocation[] CITIZEN_TEXTURES = java.util.stream.Stream.of(
            "ochre", "teal", "blue", "green", "wine", "sand", "slate", "rust")
            .map(name -> ResourceLocation.fromNamespaceAndPath("exiledsettlement",
                    "textures/entity/citizen/" + name + ".png"))
            .toArray(ResourceLocation[]::new);

    public SettlementCitizenRenderer(EntityRendererProvider.Context context) {
        super(context, new SettlementCitizenModel(context.bakeLayer(ModelLayers.PLAYER)), 0.5F);
        ysmAvailable = YsmCompatibility.available();
        skipEmptySkinLayers(context.getResourceManager());
        addLayer(new CitizenWinterClothingLayer(this));
        addLayer(new HumanoidArmorLayer<>(
                this,
                new HumanoidArmorModel<>(context.bakeLayer(ModelLayers.PLAYER_INNER_ARMOR)),
                new HumanoidArmorModel<>(context.bakeLayer(ModelLayers.PLAYER_OUTER_ARMOR)),
                context.getModelManager()
        ));
    }

    /** Renderer instances are rebuilt on resource reload. Keep the shared model complete
     * whenever one of the selected skins paints an outer clothing layer. */
    private void skipEmptySkinLayers(ResourceManager resources) {
        // Shader packs can use an otherwise transparent quad for a custom pass. Keep the
        // complete mesh for Iris (including switches without a game resource reload) and
        // for resource packs that supply their own Minecraft core shaders or includes.
        if (ModList.get().isLoaded("iris") || resources.listResources("shaders",
                location -> location.getNamespace().equals("minecraft")).values().stream()
                .anyMatch(resource -> !resource.sourcePackId().equals("vanilla"))) return;
        for (var texture : CITIZEN_TEXTURES) {
            var resource = resources.getResource(texture);
            if (resource.isEmpty() || resources.getResource(texture.withSuffix(".mcmeta")).isPresent()) return;
            try (var stream = resource.get().open(); var image = NativeImage.read(stream)) {
                if (image.getWidth() != 64 || image.getHeight() != 64
                        || painted(image, 0, 32, 56, 48)
                        || painted(image, 0, 48, 16, 64)
                        || painted(image, 48, 48, 64, 64)) return;
            } catch (IOException | RuntimeException failure) {
                return;
            }
        }
        model.jacket.skipDraw = true;
        model.leftSleeve.skipDraw = true;
        model.rightSleeve.skipDraw = true;
        model.leftPants.skipDraw = true;
        model.rightPants.skipDraw = true;
    }

    private static boolean painted(NativeImage image, int left, int top, int right, int bottom) {
        for (int y = top; y < bottom; y++)
            for (int x = left; x < right; x++)
                if ((image.getPixelRGBA(x,y) >>> 24) != 0) return true;
        return false;
    }

    @Override
    public ResourceLocation getTextureLocation(SettlementCitizenEntity entity) {
        return CITIZEN_TEXTURES[Math.floorMod(entity.skinVariant(), CITIZEN_TEXTURES.length)];
    }

    @Override
    public void render(SettlementCitizenEntity entity, float entityYaw, float partialTick,
                       PoseStack poseStack, MultiBufferSource buffers, int packedLight) {
        if (!ysmAvailable || !YsmCitizenRendererBridge.render(
                entity, entityYaw, partialTick, poseStack, buffers, packedLight)) {
            super.render(entity, entityYaw, partialTick, poseStack, buffers, packedLight);
        }
    }
}
