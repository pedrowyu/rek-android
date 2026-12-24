package com.poise.android.rek

/** Maps calibrated local face displacement to the camera orbit around a model.
 * It intentionally does not claim to track facial expressions or bone pose. */
internal data class StudioModelMotion(val yaw: Float,val pitch: Float,val roll: Float,val zoom: Float) {
    companion object {
        fun from(layer:StudioLayer,motion:AvatarMotion):StudioModelMotion {
            fun finite(x:Float,fallback:Float=0f)=if(x.isFinite()) x else fallback
            val amount=if(layer.modelTracking && motion.at>0L) finite(layer.modelMotionStrength).coerceIn(0f,1f) else 0f
            if(amount==0f) return StudioModelMotion(finite(layer.modelYaw).coerceIn(-180f,180f),0f,0f,1f)
            return StudioModelMotion(
                finite(layer.modelYaw).coerceIn(-180f,180f)+finite(motion.x).coerceIn(-.22f,.22f)*95f*amount,
                finite(motion.y).coerceIn(-.22f,.22f)*70f*amount,
                finite(motion.roll).coerceIn(-20f,20f)*amount,
                1f+(finite(motion.scale,1f).coerceIn(.8f,1.2f)-1f)*amount
            )
        }
    }
}
