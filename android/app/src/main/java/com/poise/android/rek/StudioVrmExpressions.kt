package com.poise.android.rek

import com.google.android.filament.Engine
import com.google.android.filament.gltfio.FilamentAsset
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal data class StudioVrmSettings(val expression:String="none",val strength:Float=1f,val blink:Boolean=false,val lips:Boolean=false,val lipStrength:Float=1f,val spring:Boolean=false,val springStrength:Float=1f){
    val animated get()=blink||lips||spring
    fun json()=JSONObject().put("expression",expression).put("strength",strength.toDouble()).put("blink",blink).put("lips",lips).put("lipStrength",lipStrength.toDouble()).put("spring",spring).put("springStrength",springStrength.toDouble())
    companion object{
        val EXPRESSIONS=listOf("none","happy","angry","sad","relaxed","surprised","neutral")
        fun read(o:JSONObject?):StudioVrmSettings{
            if(o==null)return StudioVrmSettings()
            fun strength(k:String)=o.optDouble(k,1.0).toFloat().let{if(it.isFinite())it.coerceIn(0f,1f)else 1f}
            return StudioVrmSettings(o.optString("expression").takeIf{it in EXPRESSIONS}?:"none",strength("strength"),o.optBoolean("blink"),o.optBoolean("lips"),strength("lipStrength"),o.optBoolean("spring"),strength("springStrength"))
        }
    }
}
internal data class VrmMorph(val node:Int,val index:Int,val weight:Float)
internal data class VrmExpression(val binds:List<VrmMorph>,val binary:Boolean=false,val blinkOverride:String="none",val mouthOverride:String="none")

/** Read official 0.x mesh-index and 1.0 node-index morph bindings.
 * Rename nodes only in the in-memory loader copy, giving exact index-to-entity
 * mapping even for duplicate or missing original node names. Original files stay intact. */
internal class StudioVrmModel(val bytes:ByteArray,val expressions:Map<String,VrmExpression>,val springs:List<VrmSpringSpec> = emptyList()){
    companion object{
        private const val MAGIC=0x46546c67
        private const val JSON=0x4e4f534a
        fun nodeName(index:Int)="rek_vrm_node_"+index
        fun prepare(bytes:ByteArray):StudioVrmModel{
            val doc=StudioModelImport.document(bytes)
            val ext=doc.optJSONObject("extensions")?:return StudioVrmModel(bytes,emptyMap())
            val nodes=doc.optJSONArray("nodes")?:return StudioVrmModel(bytes,emptyMap())
            if(nodes.length()>20000)return StudioVrmModel(bytes,emptyMap())
            val result=linkedMapOf<String,VrmExpression>()
            fun weight(v:Double,divisor:Double)=if(v.isFinite())(v/divisor).toFloat().coerceIn(0f,1f)else 0f
            val one=ext.optJSONObject("VRMC_vrm")?.optJSONObject("expressions")?.optJSONObject("preset")
            if(one!=null){
                val keys=one.keys()
                while(keys.hasNext()){
                    val key=keys.next();val e=one.optJSONObject(key)?:continue
                    val binds=e.optJSONArray("morphTargetBinds")?:continue
                    val values=ArrayList<VrmMorph>()
                    for(i in 0 until minOf(binds.length(),4096)){
                        val b=binds.optJSONObject(i)?:continue
                        val n=b.optInt("node",-1);val index=b.optInt("index",-1)
                        if(n in 0 until nodes.length()&&index in 0..255)values.add(VrmMorph(n,index,weight(b.optDouble("weight",0.0),1.0)))
                    }
                    if(values.isNotEmpty())result[key]=VrmExpression(values,e.optBoolean("isBinary"),e.optString("overrideBlink","none"),e.optString("overrideMouth","none"))
                }
            }else{
                val groups=ext.optJSONObject("VRM")?.optJSONObject("blendShapeMaster")?.optJSONArray("blendShapeGroups")
                val aliases=mapOf("joy" to "happy","sorrow" to "sad","fun" to "relaxed","a" to "aa","blink_l" to "blinkLeft","blink_r" to "blinkRight")
                val meshNodes=mutableMapOf<Int,MutableList<Int>>()
                for(n in 0 until nodes.length()){
                    val m=nodes.optJSONObject(n)?.optInt("mesh",-1)?:-1
                    if(m>=0)meshNodes.getOrPut(m){mutableListOf()}.add(n)
                }
                if(groups!=null)for(i in 0 until minOf(groups.length(),256)){
                    val e=groups.optJSONObject(i)?:continue
                    val preset=e.optString("presetName").lowercase(java.util.Locale.ROOT)
                    if(preset.isBlank()||preset=="unknown")continue
                    val binds=e.optJSONArray("binds")?:continue
                    val values=ArrayList<VrmMorph>()
                    for(j in 0 until minOf(binds.length(),4096)){
                        val b=binds.optJSONObject(j)?:continue
                        val index=b.optInt("index",-1)
                        if(index !in 0..255)continue
                        for(n in meshNodes[b.optInt("mesh",-1)].orEmpty()){
                            if(values.size>=4096)break
                            values.add(VrmMorph(n,index,weight(b.optDouble("weight",0.0),100.0)))
                        }
                    }
                    if(values.isNotEmpty())result[aliases[preset]?:preset]=VrmExpression(values,e.optBoolean("isBinary"))
                }
            }
            val springs=StudioVrmSpringParser.parse(doc)
            val toonFallback=StudioVrmMaterialFallback.apply(doc)
            if(result.isEmpty()&&springs.isEmpty()&&!toonFallback)return StudioVrmModel(bytes,emptyMap())
            if(result.isNotEmpty()||springs.isNotEmpty()||toonFallback)for(i in 0 until nodes.length())nodes.getJSONObject(i).put("name",nodeName(i))
            val encoded=doc.toString().toByteArray(Charsets.UTF_8)
            val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val updated=if(bytes.size>=20&&b.getInt(0)==MAGIC){
                val oldEnd=20+b.getInt(12)
                val padded=(encoded.size+3)/4*4
                val total=20+padded+bytes.size-oldEnd
                require(total<=StudioModelImport.MAX_BYTES+2*1024*1024)
                val out=ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
                out.putInt(MAGIC).putInt(2).putInt(total).putInt(padded).putInt(JSON).put(encoded)
                repeat(padded-encoded.size){out.put(32.toByte())}
                out.put(bytes,oldEnd,bytes.size-oldEnd)
                out.array()
            }else encoded
            return StudioVrmModel(updated,result,springs)
        }
    }
}

/** Procedural amplitude, not phoneme or facial-emotion inference. */
internal object StudioVrmMotion{
    fun blink(elapsed:Long):Float{
        val time=elapsed.coerceAtLeast(0L)%4200L
        return (1f-abs(time-3900L)/110f).coerceIn(0f,1f)
    }
    fun mouth(db:Float?,strength:Float):Float{
        if(db==null||!db.isFinite())return 0f
        return ((db+48f)/34f).coerceIn(0f,1f)*strength.coerceIn(0f,1f)
    }
    fun weights(expressions:Map<String,VrmExpression>,settings:StudioVrmSettings,elapsed:Long,db:Float?):Map<VrmMorph,Float>{
        val result=linkedMapOf<VrmMorph,Float>()
        fun amount(e:VrmExpression,v:Float)=if(e.binary){if(v>.5f)1f else 0f}else v.coerceIn(0f,1f)
        val manual=expressions[settings.expression]
        val m=manual?.let{amount(it,settings.strength)}?:0f
        fun factor(mode:String)=when(mode){"block"->if(m>0f)0f else 1f;"blend"->1f-m;else->1f}
        fun add(e:VrmExpression?,v:Float,f:Float=1f){
            if(e==null)return
            val a=if(e.binary&&f<1f)0f else amount(e,v)*f
            for(bind in e.binds){
                val key=bind.copy(weight=1f)
                result[key]=((result[key]?:0f)+a*bind.weight).coerceIn(0f,1f)
            }
        }
        add(manual,m)
        if(settings.blink){
            val f=factor(manual?.blinkOverride?:"none")
            if(expressions.containsKey("blink"))add(expressions["blink"],blink(elapsed),f)
            else{add(expressions["blinkLeft"],blink(elapsed),f);add(expressions["blinkRight"],blink(elapsed),f)}
        }
        if(settings.lips)add(expressions["aa"],mouth(db,settings.lipStrength),factor(manual?.mouthOverride?:"none"))
        return result
    }
}

/** Only bound morph targets are changed. Other morph indices remain untouched.
 * Restore controlled indices every frame, including switching duplicated layers. */
internal class StudioVrmFace(private val engine:Engine,asset:FilamentAsset,private val expressions:Map<String,VrmExpression>){
    private val targets=mutableMapOf<Pair<Int,Int>,Int>()
    init{
        val manager=engine.renderableManager
        for(b in expressions.values.flatMap{it.binds}.distinctBy{it.node to it.index}){
            val entity=asset.getFirstEntityByName(StudioVrmModel.nodeName(b.node))
            if(entity==0)continue
            val i=manager.getInstance(entity)
            if(i!=0&&b.index<manager.getMorphTargetCount(i))targets[b.node to b.index]=entity
        }
    }
    fun apply(settings:StudioVrmSettings,elapsed:Long,db:Float?){
        val values=StudioVrmMotion.weights(expressions,settings,elapsed,db)
        val manager=engine.renderableManager
        for((key,entity) in targets){
            val instance=manager.getInstance(entity)
            if(instance!=0)manager.setMorphWeights(instance,floatArrayOf(values[VrmMorph(key.first,key.second,1f)]?:0f),key.second)
        }
    }
}


/** MToon compatibility fallback, not a custom MToon shader. VRM 1.0
 * explicitly permits KHR_materials_unlit when full toon shading is unavailable.
 * Keep original assets intact and preserve their glTF base textures/alpha.
 * VRM 0.x materialProperties supply missing base properties only. */
internal object StudioVrmMaterialFallback {
    private const val MTOON="VRMC_materials_mtoon"
    private const val UNLIT="KHR_materials_unlit"
    fun apply(doc:JSONObject):Boolean {
        val materials=doc.optJSONArray("materials")?:return false
        if(materials.length()>4096)return false
        val legacy=doc.optJSONObject("extensions")?.optJSONObject("VRM")?.optJSONArray("materialProperties")
        val converted=mutableSetOf<Int>()
        val textureCount=doc.optJSONArray("textures")?.length()?:0
        for(i in 0 until materials.length()){
            val mat=materials.optJSONObject(i)?:continue
            val ext=mat.optJSONObject("extensions")?:JSONObject()
            val modern=ext.optJSONObject(MTOON)!=null
            val old=legacy?.optJSONObject(i)?.takeIf{it.optString("shader")=="VRM/MToon"}
            if(!modern&&old==null)continue
            val pbr=mat.optJSONObject("pbrMetallicRoughness")?:JSONObject()
            if(!modern&&old!=null){
                val color=old.optJSONObject("vectorProperties")?.optJSONArray("_Color")
                if(!pbr.has("baseColorFactor")&&color!=null&&color.length()>=4){
                    val safe=org.json.JSONArray()
                    for(j in 0..3){val value=color.optDouble(j,1.0);safe.put(if(value.isFinite())value.coerceIn(0.0,1.0)else 1.0)}
                    pbr.put("baseColorFactor",safe)
                }
                val tex=old.optJSONObject("textureProperties")?.optInt("_MainTex",-1)?:-1
                if(!pbr.has("baseColorTexture")&&tex in 0 until textureCount)pbr.put("baseColorTexture",JSONObject().put("index",tex))
                val floats=old.optJSONObject("floatProperties")
                if(!mat.has("alphaMode"))mat.put("alphaMode",when(floats?.optInt("_BlendMode",0)){1->"MASK";2,3->"BLEND";else->"OPAQUE"})
                if(mat.optString("alphaMode")=="MASK"&&!mat.has("alphaCutoff")){
                    val v=floats?.optDouble("_Cutoff",.5)?:.5
                    mat.put("alphaCutoff",if(v.isFinite())v.coerceIn(0.0,1.0)else .5)
                }
                if(!mat.has("doubleSided")&&floats?.optInt("_CullMode",2)==0)mat.put("doubleSided",true)
            }
            mat.put("pbrMetallicRoughness",pbr.put("metallicFactor",0).put("roughnessFactor",1))
            ext.remove(MTOON)
            // Unlit and specular/glossiness are mutually exclusive.
            ext.remove("KHR_materials_pbrSpecularGlossiness")
            ext.put(UNLIT,JSONObject())
            mat.put("extensions",ext)
            converted.add(i)
        }
        if(converted.isEmpty())return false
        val meshes=doc.optJSONArray("meshes")
        if(meshes!=null)for(i in 0 until meshes.length()){
            val primitives=meshes.optJSONObject(i)?.optJSONArray("primitives")?:continue
            for(j in 0 until primitives.length()){
                val p=primitives.optJSONObject(j)?:continue
                if(p.optInt("material",-1) in converted){
                    // MToon ignores vertex colors; don't accidentally tint the base texture.
                    p.optJSONObject("attributes")?.let{it.remove("COLOR_0");it.remove("COLOR_1")}
                }
            }
        }
        for(key in listOf("extensionsUsed","extensionsRequired")){
            val old=doc.optJSONArray(key)
            val next=org.json.JSONArray()
            var unlit=false
            if(old!=null)for(i in 0 until old.length()){
                val e=old.optString(i)
                if(e==MTOON)continue
                if(e==UNLIT)unlit=true
                if(e.isNotBlank())next.put(e)
            }
            if(key=="extensionsUsed"&&!unlit)next.put(UNLIT)
            if(old!=null||key=="extensionsUsed")doc.put(key,next)
        }
        return true
    }
}
