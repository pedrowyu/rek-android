package com.poise.android.rek

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.Filament
import com.google.android.filament.EntityManager
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.SwapChainFlags
import com.google.android.filament.Texture
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.sin

/** Beta offscreen GPU renderer. The Filament engine has one owner thread even
 * when Compose preview coroutines move between IO threads. One engine per scene
 * renderer, multiple models share it; no camera or network access is needed.
 * VRM is loaded through its glTF 2.0 mesh/skin/material representation only.
 * MToon materials (VRM 1.0 VRMC_materials_mtoon / VRM 0.x materialProperties)
 * get a custom lit toon material from StudioMToon.kt; when a model has
 * outlines, a second gltfio instance of the same asset renders the inverted
 * hull and is driven with identical animation/morph/spring state. */
internal class StudioAvatar3DRenderer(private val context: Context): AutoCloseable {
    private val thread=HandlerThread("REK 3D render").apply { start() }
    private val handler=Handler(thread.looper)
    @Volatile private var closed=false
    private var gpu: Gpu?=null

    fun render(layer: StudioLayer,elapsed: Long,motion: AvatarMotion = AvatarMotion()): Bitmap {
        val task=CompletableFuture<Bitmap>()
        synchronized(this) {
            check(!closed)
            check(handler.post {
                if (!task.isCancelled) {
                    try {
                        val renderer=gpu ?: Gpu(context.applicationContext).also { gpu=it }
                        val bitmap=renderer.render(layer,elapsed,motion)
                        // A timeout/interruption cannot leave an unclaimed native bitmap.
                        if(!task.complete(bitmap)) bitmap.recycle()
                    } catch(e:Throwable) { task.completeExceptionally(e) }
                }
            })
        }
        fun abandon() {
            if(!task.cancel(false)) runCatching { task.getNow(null)?.recycle() }
        }
        return try { task.get(30,TimeUnit.SECONDS) }
        catch(e:ExecutionException) { throw IllegalStateException("3D render failed",e.cause) }
        catch(e:InterruptedException) { abandon(); throw e }
        catch(e:TimeoutException) { abandon(); throw IllegalStateException("3D render timed out",e) }
    }
    @Synchronized override fun close() {
        if(closed)return
        closed=true
        handler.post {
            try { gpu?.close(); gpu=null } finally { thread.quitSafely() }
        }
    }

    private class Gpu(private val context: Context): AutoCloseable {
        companion object { private const val SIZE=320; private const val MODEL_BUDGET=96L*1024*1024 }
        private val cleanup=mutableListOf<()->Unit>()
        private fun <T> own(value:T, release:(T)->Unit):T { cleanup.add { release(value) }; return value }
        private val assets=linkedMapOf<String,FilamentAsset>()
        private val faces=mutableMapOf<String,StudioVrmFace>()
        private val springs=mutableMapOf<String,StudioVrmSpringRuntime>()
        // MToon outline instance state, only for models with outlines.
        private val outlineInstances=mutableMapOf<String,FilamentInstance>()
        private val outlineFaces=mutableMapOf<String,StudioVrmFace>()
        private val outlineSprings=mutableMapOf<String,StudioVrmSpringRuntime>()
        private val mtoonRuntimes=mutableMapOf<String,StudioMToonRuntime>()
        private var bytesUsed=0L
        private val entities: EntityManager
        private val engine: Engine
        private val swap: com.google.android.filament.SwapChain
        private val renderer: Renderer
        private val scene: com.google.android.filament.Scene
        private val view: View
        private val camera: Camera
        private val loader: AssetLoader
        private val mtoonCache: StudioMToonMaterialCache
        private var active: FilamentAsset?=null
        private var activeOutline: FilamentInstance?=null
        // Reuse only buffers whose GPU readback has actually completed.
        private var reusablePixels:ByteBuffer?=null
        private val argb=IntArray(SIZE*SIZE)

        init {
            try {
                Filament.init()
                Gltfio.init()
                entities=EntityManager.get()
                engine=own(Engine.create(Engine.Backend.OPENGL)) { it.destroy() }
                swap=own(engine.createSwapChain(SIZE,SIZE,SwapChainFlags.CONFIG_TRANSPARENT or SwapChainFlags.CONFIG_READABLE)) { engine.destroySwapChain(it) }
                renderer=own(engine.createRenderer()) { engine.destroyRenderer(it) }
                scene=own(engine.createScene()) { engine.destroyScene(it) }
                view=own(engine.createView()) { engine.destroyView(it) }
                val cameraId=own(entities.create()) { entities.destroy(it) }
                camera=own(engine.createCamera(cameraId)) { engine.destroyCameraComponent(cameraId) }
                view.setScene(scene)
                view.setCamera(camera)
                view.setViewport(Viewport(0,0,SIZE,SIZE))
                view.setBlendMode(View.BlendMode.TRANSLUCENT)
                view.setPostProcessingEnabled(false)
                renderer.setClearOptions(Renderer.ClearOptions().apply { clear=true; clearColor=floatArrayOf(0f,0f,0f,0f) })
                camera.setExposure(16f,1f/125f,100f)
                val materials=own(UbershaderProvider(engine)) { it.destroyMaterials(); it.destroy() }
                loader=own(AssetLoader(engine,materials,entities)) { it.destroy() }
                // Compiled MToon materials are shared across models; the cache
                // is destroyed (reverse cleanup order) before the engine.
                mtoonCache=own(StudioMToonMaterialCache(engine)) { it.close() }
                fun light(x:Float,y:Float,z:Float,intensity:Float) {
                    val id=own(entities.create()) { entities.destroy(it) }
                    LightManager.Builder(LightManager.Type.DIRECTIONAL)
                        .direction(x,y,z).intensity(intensity).color(1f,1f,1f).castShadows(false).build(engine,id)
                    cleanup.add { scene.removeEntity(id); engine.destroyEntity(id) }
                    scene.addEntity(id)
                }
                light(-.4f,-.7f,-1f,100000f)
                light(.7f,-.15f,.6f,35000f)
                light(.7f,-.3f,-.5f,25000f)
            } catch(e:Throwable) {
                releaseOwned()
                throw e
            }
        }

        private fun load(id:String):FilamentAsset {
            assets[id]?.let { return it }
            val file=StudioProjects.modelAsset(context,id)
            require(bytesUsed+file.length()<=MODEL_BUDGET) { "Model memory budget exceeded" }
            val bytes=StudioModelImport.read(file)
            val model=StudioVrmModel.prepare(bytes)
            val buffer=ByteBuffer.allocateDirect(model.bytes.size)
            buffer.put(model.bytes).flip()
            // Two instances share geometry buffers: [0] is the visible model,
            // [1] renders only MToon outlines. Without outlines, one instance.
            val instances=if(model.mtoon.hasOutline) arrayOfNulls<FilamentInstance>(2) else null
            val asset=checkNotNull(
                if(instances!=null) loader.createInstancedAsset(buffer,instances)
                else loader.createAsset(buffer)
            ) { "Unsupported glTF asset" }
            try {
                // No resource paths can reach the filesystem or network. Embedded
                // URI data is handled by gltfio; unresolved resources are rejected.
                require(asset.resourceUris.all { it.startsWith("data:") }) { "External resource" }
                val resources=ResourceLoader(engine,true)
                try { resources.loadResources(asset) } finally { resources.destroy() }
                asset.releaseSourceData()
                require(asset.renderableEntities.isNotEmpty())
                val outline=instances?.get(1)
                val runtime=StudioMToonRuntime.create(
                    engine,mtoonCache,bytes,model.mtoon,asset,outline)
                if(runtime!=null)mtoonRuntimes[id]=runtime
                faces[id]=StudioVrmFace(engine,asset,model.expressions)
                springs[id]=StudioVrmSpringRuntime(engine,asset,model.springs)
                if(outline!=null&&runtime!=null){
                    outlineInstances[id]=outline
                    outlineFaces[id]=StudioVrmFace(engine,model.expressions,runtime.outlineEntityForNode)
                    outlineSprings[id]=StudioVrmSpringRuntime(engine,model.springs,runtime.outlineEntityForNode)
                }
                assets[id]=asset
                bytesUsed+=bytes.size
                return asset
            } catch(e:Throwable) {
                faces.remove(id); springs.remove(id)
                outlineInstances.remove(id); outlineFaces.remove(id); outlineSprings.remove(id)
                mtoonRuntimes.remove(id)?.close()
                loader.destroyAsset(asset); throw e
            }
        }

        fun render(layer:StudioLayer,elapsed:Long,motion:AvatarMotion):Bitmap {
            val asset=load(layer.value)
            val outline=outlineInstances[layer.value]
            if(active!==asset) {
                active?.let { scene.removeEntities(it.entities) }
                activeOutline?.let { scene.removeEntities(it.entities) }
                scene.addEntities(asset.entities)
                outline?.let { scene.addEntities(it.entities) }
                active=asset
                activeOutline=outline
            }
            val animator=asset.instance.animator
            val outlineAnimator=outline?.animator
            springs[layer.value]?.restore()
            outlineSprings[layer.value]?.restore()
            if(animator.animationCount>0) {
                val duration=animator.getAnimationDuration(0)
                val seconds=if(layer.modelAnimate && duration>0f) (elapsed/1000f)%duration else 0f
                animator.applyAnimation(0,seconds)
                outlineAnimator?.applyAnimation(0,seconds)
            }
            val status=RekLiveService.state.value
            val now=android.os.SystemClock.elapsedRealtime()
            val voice=if(status.phase=="live"&&!status.voiceMuted&&now-status.voicePeakAt in 0L..400L)status.voicePeakDb else null
            faces[layer.value]?.apply(layer.vrm,elapsed,voice)
            outlineFaces[layer.value]?.apply(layer.vrm,elapsed,voice)
            springs[layer.value]?.apply(layer.id,layer.vrm.spring,layer.vrm.springStrength,elapsed)
            outlineSprings[layer.value]?.apply(layer.id,layer.vrm.spring,layer.vrm.springStrength,elapsed)
            animator.updateBoneMatrices()
            outlineAnimator?.updateBoneMatrices()
            mtoonRuntimes[layer.value]?.frame(elapsed)
            val center=asset.boundingBox.center
            val half=asset.boundingBox.halfExtent
            require(center.all { it.isFinite() } && half.all { it.isFinite() })
            val radius=maxOf(half[0],half[1],half[2],.0001f).toDouble()
            val pose=StudioModelMotion.from(layer,motion)
            val angle=Math.toRadians(pose.yaw.toDouble())
            val pitch=Math.toRadians(pose.pitch.toDouble())
            val roll=Math.toRadians(pose.roll.toDouble())
            val distance=radius*4.5
            val extent=radius*1.65/pose.zoom
            camera.setProjection(Camera.Projection.ORTHO,-extent,extent,-extent,extent,radius*.02,radius*12)
            // Screen-space MToon outline width is a fraction of frame height;
            // the outline vertex shader reads the ortho height from here.
            view.setMaterialGlobal(0,floatArrayOf((extent*2).toFloat(),0f,0f,0f))
            // Camera orbit relative to face displacement, not skeletal or expression tracking.
            camera.lookAt(center[0]+sin(angle)*cos(pitch)*distance,center[1]+sin(pitch)*distance,center[2]+cos(angle)*cos(pitch)*distance,
                center[0].toDouble(),center[1].toDouble(),center[2].toDouble(),sin(roll),cos(roll),0.0)
            val pixels=reusablePixels ?: ByteBuffer.allocateDirect(SIZE*SIZE*4)
            reusablePixels=null
            pixels.clear()
            val ready=CountDownLatch(1)
            val descriptor=Texture.PixelBufferDescriptor(pixels,Texture.Format.RGBA,Texture.Type.UBYTE,1,0,0,0,
                Handler(Looper.getMainLooper()),Runnable { ready.countDown() })
            // The offscreen frame has no presentation-vsync dependency.
            check(renderer.beginFrame(swap,System.nanoTime())) { "GPU frame unavailable" }
            try { renderer.render(view); renderer.readPixels(0,0,SIZE,SIZE,descriptor) } finally { renderer.endFrame() }
            engine.flushAndWait()
            check(ready.await(3,TimeUnit.SECONDS)) { "GPU readback timed out" }
            reusablePixels=pixels
            pixels.rewind()
            for(i in argb.indices) {
                val r=pixels.get().toInt() and 255; val g=pixels.get().toInt() and 255
                val b=pixels.get().toInt() and 255; val a=pixels.get().toInt() and 255
                // Filament translucent composition is premultiplied; Android's
                // IntArray constructor expects straight ARGB.
                fun straight(v:Int)=if(a==0) 0 else (v*255/a).coerceAtMost(255)
                argb[i]=Color.argb(a,straight(r),straight(g),straight(b))
            }
            return Bitmap.createBitmap(argb,SIZE,SIZE,Bitmap.Config.ARGB_8888)
        }
        private fun releaseOwned() {
            cleanup.asReversed().forEach { release -> runCatching { release() } }
            cleanup.clear()
        }
        override fun close() {
            active?.let { runCatching { scene.removeEntities(it.entities) } }
            activeOutline?.let { runCatching { scene.removeEntities(it.entities) } }
            // Material instances/textures die before assets and before the
            // shared material cache (released via cleanup, before the engine).
            mtoonRuntimes.values.forEach { runCatching { it.close() } }
            mtoonRuntimes.clear()
            assets.values.forEach { runCatching { loader.destroyAsset(it) } }
            assets.clear(); faces.clear(); springs.clear()
            outlineInstances.clear(); outlineFaces.clear(); outlineSprings.clear()
            active=null; activeOutline=null; reusablePixels=null
            runCatching { engine.flushAndWait() }
            releaseOwned()
        }
    }
}
