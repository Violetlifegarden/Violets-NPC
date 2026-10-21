package com.huashanlunjian.glbrender.mixin;

import com.huashanlunjian.glbrender.client.npc.GlbCameraController;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Applies a scripted camera shot after vanilla has finished positioning the camera.
 *
 * NeoForge's `ViewportEvent.ComputeCameraAngles` fires mid-setup and only carries yaw/pitch/roll, so it cannot move the
 * camera. `setup` returns the final position and rotation, which is where a shot can safely replace both: nothing
 * later in the frame recomputes them.
 */
@Mixin(Camera.class)
public abstract class GlbCameraMixin {
    // Protected in Camera: the same two setters vanilla uses while computing the third-person offset.
    @Shadow
    protected abstract void setPosition(Vec3 position);

    // The three-arg overload also sets the roll, which Camera.setup itself leaves at zero.
    @Shadow
    protected abstract void setRotation(float yaw, float pitch, float roll);

    @Shadow
    public abstract Vec3 getPosition();

    @Shadow
    public abstract float getYRot();

    @Shadow
    public abstract float getXRot();

    @Inject(method = "setup", at = @At("RETURN"))
    private void glbrender$applyScriptedShot(
        BlockGetter level, Entity entity, boolean detached, boolean thirdPerson, float partialTick, CallbackInfo ci
    ) {
        GlbCameraController.Pose pose =
            GlbCameraController.INSTANCE.render(getPosition(), getYRot(), getXRot(), partialTick);
        if (pose == null) {
            return;
        }
        setPosition(pose.getPosition());
        setRotation(pose.getYaw(), pose.getPitch(), pose.getRoll());
    }
}
