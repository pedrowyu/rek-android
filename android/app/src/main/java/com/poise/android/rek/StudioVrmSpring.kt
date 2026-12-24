package com.poise.android.rek

import android.opengl.Matrix
import com.google.android.filament.Engine
import com.google.android.filament.gltfio.FilamentAsset
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

internal data class SpringVec(val x:Float,val y:Float,val z:Float){
    operator fun plus(o:SpringVec)=SpringVec(x+o.x,y+o.y,z+o.z)
    operator fun minus(o:SpringVec)=SpringVec(x-o.x,y-o.y,z-o.z)
    operator fun times(s:Float)=SpringVec(x*s,y*s,z*s)
    fun dot(o:SpringVec)=x*o.x+y*o.y+z*o.z
    fun cross(o:SpringVec)=SpringVec(y*o.z-z*o.y,z*o.x-x*o.z,x*o.y-y*o.x)
    fun length()=sqrt(dot(this))
    fun unit(fallback:SpringVec=DOWN):SpringVec{val l=length();return if(l.isFinite()&&l>1e-6f)this*(1f/l)else fallback}
    companion object{val ZERO=SpringVec(0f,0f,0f);val DOWN=SpringVec(0f,-1f,0f)}
}
internal data class VrmSpringCollider(val node:Int,val offset:SpringVec,val tail:SpringVec?,val radius:Float)
internal data class VrmSpringSpec(val head:Int,val tail:Int,val center:Int,val stiffness:Float,val gravity:SpringVec,val power:Float,val drag:Float,val radius:Float,val colliders:List<VrmSpringCollider>)
internal object StudioVrmSpringParser{
    private fun arr(o:JSONObject?,key:String)=o?.optJSONArray(key)?:JSONArray()
    private fun num(o:JSONObject,key:String,default:Float,max:Float)=o.optDouble(key,default.toDouble()).toFloat().let{if(it.isFinite())it.coerceIn(0f,max)else default}
    private fun vec(o:Any?,fallback:SpringVec=SpringVec.ZERO):SpringVec{
        fun f(i:Int,k:String,d:Float)=when(o){is JSONArray->o.optDouble(i,d.toDouble());is JSONObject->o.optDouble(k,d.toDouble());else->d.toDouble()}.toFloat().let{if(it.isFinite())it.coerceIn(-1000f,1000f)else d}
        return SpringVec(f(0,"x",fallback.x),f(1,"y",fallback.y),f(2,"z",fallback.z))
    }
    private fun ids(a:JSONArray)=List(minOf(a.length(),1024)){a.optInt(it,-1)}
    fun parse(doc:JSONObject):List<VrmSpringSpec>{
        val nodes=arr(doc,"nodes");val ext=doc.optJSONObject("extensions")?:return emptyList()
        if(nodes.length()==0||nodes.length()>20000)return emptyList()
        val children=List(nodes.length()){i->ids(arr(nodes.optJSONObject(i),"children")).filter{it in 0 until nodes.length()}}
        val parent=IntArray(nodes.length()){-1}
        for(i in children.indices)for(j in children[i])parent[j]=i
        fun depth(n:Int):Int{var a=n;var d=0;while(a in parent.indices&&d<512){a=parent[a];d++};return d}
        fun ancestor(h:Int,t:Int):Boolean{var a=t;repeat(512){a=parent.getOrElse(a){-1};if(a==h)return true;if(a<0)return false};return false}
        val out=linkedMapOf<Int,VrmSpringSpec>()
        fun add(h:Int,t:Int,center:Int,o:JSONObject,cols:List<VrmSpringCollider>,legacy:Boolean){
            if(h !in parent.indices||t !in parent.indices||h==t||!ancestor(h,t)||out.size>=256||h in out)return
            val g=vec(o.opt("gravityDir"),SpringVec.DOWN).unit()
            out[h]=VrmSpringSpec(h,t,center.takeIf{it in parent.indices&&ancestor(it,h)}?:-1,num(o,if(legacy)"stiffiness" else "stiffness",1f,10f),g,num(o,"gravityPower",0f,10f),num(o,"dragForce",.5f,1f),num(o,"hitRadius",0f,2f),cols.take(64))
        }
        val modern=ext.optJSONObject("VRMC_springBone")
        if(modern!=null){
            val raw=arr(modern,"colliders")
            val cols=List(minOf(raw.length(),512)){i->
                val c=raw.optJSONObject(i);val n=c?.optInt("node",-1)?:-1
                val shape=c?.optJSONObject("shape");val sphere=shape?.optJSONObject("sphere");val capsule=shape?.optJSONObject("capsule");val s=sphere?:capsule
                if(n !in parent.indices||s==null)null else VrmSpringCollider(n,vec(s.opt("offset")),capsule?.let{vec(it.opt("tail"))},num(s,"radius",0f,2f))
            }
            val groups=arr(modern,"colliderGroups");val chains=arr(modern,"springs")
            for(i in 0 until minOf(chains.length(),256)){
                val c=chains.optJSONObject(i)?:continue
                val hits=ids(arr(c,"colliderGroups")).flatMap{g->ids(arr(groups.optJSONObject(g),"colliders"))}.distinct().mapNotNull{cols.getOrNull(it)}.take(64)
                val joints=arr(c,"joints")
                for(j in 0 until (minOf(joints.length(),257)-1).coerceAtLeast(0)){
                    val h=joints.optJSONObject(j)?:continue;val t=joints.optJSONObject(j+1)?:continue
                    add(h.optInt("node",-1),t.optInt("node",-1),c.optInt("center",-1),h,hits,false)
                }
            }
        }else{
            val old=ext.optJSONObject("VRM")?.optJSONObject("secondaryAnimation")?:return emptyList()
            val groups=arr(old,"colliderGroups")
            val cols=List(minOf(groups.length(),512)){i->
                val g=groups.optJSONObject(i);val n=g?.optInt("node",-1)?:-1;val a=arr(g,"colliders")
                if(n !in parent.indices)emptyList() else List(minOf(a.length(),64)){j->a.optJSONObject(j)}.filterNotNull().map{VrmSpringCollider(n,vec(it.opt("offset")),null,num(it,"radius",0f,2f))}
            }
            val chains=arr(old,"boneGroups")
            for(i in 0 until minOf(chains.length(),256)){
                val c=chains.optJSONObject(i)?:continue;val hits=ids(arr(c,"colliderGroups")).flatMap{cols.getOrNull(it).orEmpty()}.take(64)
                val queue=ArrayDeque<Int>();queue.addAll(ids(arr(c,"bones")).filter{it in parent.indices})
                val visited=mutableSetOf<Int>()
                while(queue.isNotEmpty()&&visited.size<1024&&out.size<256){
                    val h=queue.removeFirst();if(!visited.add(h))continue
                    val next=children[h];next.firstOrNull()?.let{add(h,it,c.optInt("center",-1),c,hits,true)}
                    queue.addAll(next)
                }
            }
        }
        return out.values.sortedBy{depth(it.head)}
    }
}
internal object StudioSpringMath{
    fun constrain(point:SpringVec,head:SpringVec,length:Float,axis:SpringVec)=head+(point-head).unit(axis)*length
    fun advance(previous:SpringVec,current:SpringVec,head:SpringVec,rest:SpringVec,dt:Float,stiff:Float,drag:Float,gravity:SpringVec):SpringVec{
        val length=(rest-head).length();val axis=(rest-head).unit()
        return constrain(current+(current-previous)*(1f-drag.coerceIn(0f,1f))+axis*(dt*stiff)+gravity*dt,head,length,axis)
    }
    fun collide(point:SpringVec,a:SpringVec,b:SpringVec,radius:Float,fallback:SpringVec):SpringVec{
        val line=b-a;val l=line.dot(line)
        val closest=if(l>1e-8f)a+line*((point-a).dot(line)/l).coerceIn(0f,1f)else a
        val delta=point-closest
        return if(delta.length()<radius)closest+delta.unit(fallback)*radius else point
    }
}
/** Experimental transform-backed Verlet solver. Animation is applied before
 * springs. Prior spring transforms are restored before the next animation.
 * [entityForNode] resolves a glTF node index to a Filament entity, so the
 * same solver can drive the main instance and the MToon outline instance.
 * Each instance needs its own runtime (separate history/restore state), but
 * both must receive identical apply() calls to stay in sync. */
internal class StudioVrmSpringRuntime(
    engine:Engine,
    specs:List<VrmSpringSpec>,
    private val entityForNode:(Int)->Int,
){
    constructor(engine:Engine,asset:FilamentAsset,specs:List<VrmSpringSpec>):
        this(engine,specs,{node->asset.getFirstEntityByName(StudioVrmModel.nodeName(node))})

    private data class Joint(val spec:VrmSpringSpec,val head:Int,val tail:Int,val center:Int,val cols:List<Pair<VrmSpringCollider,Int>>)
    private data class History(var prev:SpringVec,var current:SpringVec)
    private val tm=engine.transformManager
    private fun instance(n:Int):Int{if(n<0)return 0;val e=entityForNode(n);return if(e!=0)tm.getInstance(e)else 0}
    private val joints=specs.mapNotNull{s->
        val h=instance(s.head);val t=instance(s.tail)
        if(h==0||t==0)null else Joint(s,h,t,instance(s.center),s.colliders.mapNotNull{c->instance(c.node).takeIf{it!=0}?.let{c to it}})
    }
    private val restored=linkedMapOf<Int,FloatArray>()
    private val histories=linkedMapOf<String,MutableMap<Int,History>>()
    private val clocks=linkedMapOf<String,Long>()
    private fun matrix(i:Int,world:Boolean):FloatArray=FloatArray(16).also{if(i==0)Matrix.setIdentityM(it,0)else if(world)tm.getWorldTransform(i,it)else tm.getTransform(i,it)}
    private fun point(m:FloatArray,v:SpringVec=SpringVec.ZERO)=SpringVec(m[0]*v.x+m[4]*v.y+m[8]*v.z+m[12],m[1]*v.x+m[5]*v.y+m[9]*v.z+m[13],m[2]*v.x+m[6]*v.y+m[10]*v.z+m[14])
    private fun inverse(m:FloatArray):FloatArray?=FloatArray(16).takeIf{Matrix.invertM(it,0,m,0)}
    fun restore(){for((i,m) in restored)tm.setTransform(i,m);restored.clear()}
    fun apply(layer:String,enabled:Boolean,intensity:Float,elapsed:Long){
        if(joints.isEmpty())return
        if(!enabled||intensity<=0f){histories.remove(layer);clocks.remove(layer);return}
        if(layer !in histories&&histories.size>=16){val old=histories.keys.first();histories.remove(old);clocks.remove(old)}
        val history=histories.getOrPut(layer){mutableMapOf()}
        val last=clocks.put(layer,elapsed)
        if(last==null||elapsed<last||elapsed-last>300)history.clear()
        val dt=if(last==null)1f/60f else ((elapsed-last)/1000f).coerceIn(1f/120f,.1f)
        val strength=intensity.coerceIn(0f,1f)
        for(j in joints){
            val local=matrix(j.head,false);val world=matrix(j.head,true);val inv=inverse(world)?:continue
            val head=point(world);val rest=point(matrix(j.tail,true));val length=(rest-head).length()
            if(!length.isFinite()||length<1e-5f)continue
            val axis=(rest-head).unit();val cm=matrix(j.center,true);val ci=inverse(cm)?:continue
            val st=history.getOrPut(j.head){val tail=point(ci,rest);History(tail,tail)}
            var next=point(cm,st.current);var previous=point(cm,st.prev)
            val steps=ceil(dt/(1f/60f)).toInt().coerceIn(1,6)
            repeat(steps){
                var candidate=StudioSpringMath.advance(previous,next,head,rest,dt/steps,j.spec.stiffness,j.spec.drag,j.spec.gravity*j.spec.power)
                for((c,i) in j.cols){
                    val m=matrix(i,true)
                    candidate=StudioSpringMath.collide(candidate,point(m,c.offset),point(m,c.tail?:c.offset),c.radius+j.spec.radius,axis)
                    candidate=StudioSpringMath.constrain(candidate,head,length,axis)
                }
                previous=next;next=candidate
            }
            st.prev=point(ci,previous);st.current=point(ci,next)
            val from=point(inv,rest).unit();val to=point(inv,next).unit(from)
            val dot=from.dot(to).coerceIn(-1f,1f)
            var cross=from.cross(to)
            if(cross.length()<1e-6f){if(dot>0f)continue;cross=from.cross(if(abs(from.x)<.8f)SpringVec(1f,0f,0f)else SpringVec(0f,1f,0f))}
            val turn=cross.unit();val degrees=acos(dot)*180f/PI.toFloat()*strength
            val rotation=FloatArray(16);Matrix.setRotateM(rotation,0,degrees,turn.x,turn.y,turn.z)
            val result=FloatArray(16);Matrix.multiplyMM(result,0,local,0,rotation,0)
            if(result.all{it.isFinite()}){restored[j.head]=local;tm.setTransform(j.head,result)}
        }
    }
}
