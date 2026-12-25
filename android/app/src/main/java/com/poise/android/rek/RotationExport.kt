package com.poise.android.rek

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.io.FileOutputStream

internal object RotationWindows {
    fun mutes(items:List<MuteInterval>,start:Long,end:Long):List<MuteInterval> =
        items.mapNotNull {
            val a=maxOf(start,it.startUs);val b=minOf(end,it.endUs)
            if(b>a)MuteInterval(a-start,b-start)else null
        }
    fun gains(items:List<GainPoint>,start:Long,end:Long):List<GainPoint> =
        if(items.isEmpty())emptyList()else GainAutomation.normalize(
            listOf(GainPoint(0,GainAutomation.gainAt(items,start)))+
                items.filter{it.atUs>start&&it.atUs<end}.map{GainPoint(it.atUs-start,it.gain)})
    fun firstSample(startUs:Long,offsetUs:Long,rate:Int,trim:Int):Long =
        startUs*rate/1_000_000L-offsetUs*rate/1_000_000L+trim

    /** Align each independent WAV to the native clip's video time zero. */
    fun slice(source:File?,offsetUs:Long,trim:Int,clip:ScreenClip,rate:Int,target:File):File?{
        if(source==null||WavFiles.samples(source)<=trim)return null
        val total=WavFiles.samples(source)
        val count=(clip.durationUs*rate/1_000_000L).coerceAtLeast(1L)
        val first=firstSample(clip.startUs,offsetUs,rate,trim)
        val leading=(-first+trim).coerceIn(0L,count)
        val sourceAt=(first+leading).coerceAtLeast(trim.toLong())
        val copied=minOf(count-leading,(total-sourceAt).coerceAtLeast(0L))
        if(copied<=0L)return null
        try{
            WavFiles.placeholder(target)
            RandomAccessFile(source,"r").use{input->
                FileOutputStream(target,true).use{out->
                    val buffer=ByteArray(65536)
                    fun zeros(samples:Long){
                        buffer.fill(0)
                        var bytes=samples*2
                        while(bytes>0){val n=minOf(bytes,buffer.size.toLong()).toInt();out.write(buffer,0,n);bytes-=n}
                    }
                    zeros(leading)
                    input.seek(44+sourceAt*2)
                    var remaining=copied*2
                    while(remaining>0){
                        val n=minOf(remaining,buffer.size.toLong()).toInt()
                        input.readFully(buffer,0,n);out.write(buffer,0,n);remaining-=n
                    }
                    zeros(count-leading-copied)
                }
            }
            WavFiles.patch(target,rate)
            return target
        }catch(t:Throwable){target.delete();throw t}
    }
}
internal data class RotationSources(val raw:File?,val treated:File?,val game:File?,val call:File?,
    val voiceOffset:Long,val gameOffset:Long,val callOffset:Long,val delay:Int,val rate:Int)
internal data class RotationMix(val voice:Float,val game:Float,val call:Float,val master:Float,
    val duck:Float,val balance:Boolean,val gainDb:Float,val agc:Boolean,val gate:String,val strongBleed:Boolean,
    val voiceMutes:List<MuteInterval>,val gameMutes:List<MuteInterval>,val callMutes:List<MuteInterval>,
    val gameGains:List<GainPoint>,val callGains:List<GainPoint>)
internal data class RotationSaved(val file:File?,val uri:String?,val raw:File?,val treated:File?,val game:File?,val success:Boolean)

internal object RotationExport {
    fun save(context:Context,clips:List<ScreenClip>,id:Long,source:RotationSources,mix:RotationMix,
             autoGallery:Boolean,note:(String)->Unit,progress:(Float)->Unit):List<RotationSaved>{
        val out=mutableListOf<RotationSaved>()
        var previous=id-2000L
        for((index,clip)in clips.withIndex()){
            var clipId=maxOf(id+clip.startUs/1000L,previous+2000L)
            val dir=checkNotNull(clip.file.parentFile)
            while(File(dir,"${clipId}_rek.mp4").exists()||File(dir,"${clipId}_tracks.properties").exists())clipId+=2000L
            previous=clipId
            var raw:File?=null;var voice:File?=null;var game:File?=null;var call:File?=null
            var video=clip.file
            var uri:String?=null
            var success=false
            val final=File(dir,"${clipId}_rek.mp4")
            val filtered=File(dir,"${clipId}_rot_nobleed.wav")
            val start=clip.startUs;val end=start+clip.durationUs
            val vm=RotationWindows.mutes(mix.voiceMutes,start,end)
            val gm=RotationWindows.mutes(mix.gameMutes,start,end)
            val cm=RotationWindows.mutes(mix.callMutes,start,end)
            val gg=RotationWindows.gains(mix.gameGains,start,end)
            val cg=RotationWindows.gains(mix.callGains,start,end)
            try{
                fun cut(f:File?,offset:Long,trim:Int,name:String)=
                    RotationWindows.slice(f,offset,trim,clip,source.rate,File(dir,"${clipId}_rot_$name.wav"))
                raw=cut(source.raw,source.voiceOffset,0,"raw")
                voice=cut(source.treated,source.voiceOffset,source.delay,"voice")
                game=cut(source.game,source.gameOffset,0,"game")
                call=cut(source.call,source.callOffset,0,"call")
                var voiceForMix=voice
                if(voice!=null&&(game!=null||call!=null)){
                    val refs=listOfNotNull(game?.let{BleedCanceller.Ref(it,0L)},call?.let{BleedCanceller.Ref(it,0L)})
                    val bleed=runCatching{BleedCanceller.cancelFile(voice!!,0L,refs,source.rate,filtered,strong=mix.strongBleed)}.getOrNull()
                    if(bleed?.applied==true)voiceForMix=filtered
                }
                if(voiceForMix!=null||game!=null||call!=null){
                    Mp4Audio.join(clip.file,voiceForMix,game,source.rate,0L,0,0L,final,
                        mix.voice,mix.game,mix.master,mix.duck,mix.balance,call=call,callOffsetUs=0L,callMix=mix.call,
                        voiceMutes=vm,gameMutes=gm,callMutes=cm,gameGainAutomation=gg,callGainAutomation=cg,
                        progress={progress((index+it)/clips.size)})
                    video=final
                }else{clip.file.copyTo(final,overwrite=false);video=final}
                if(raw!=null)RecordingTracksStore.write(context,RecordingTracks(id=clipId,rawVoice=raw!!,
                    treatedVoice=voice,internal=game,call=call,rate=source.rate,voiceMix=mix.voice,
                    gameMix=mix.game,callMix=mix.call,masterMix=mix.master,duckDb=mix.duck,
                    voiceMutes=vm,gameMutes=gm,callMutes=cm,gameGainAutomation=gg,callGainAutomation=cg,
                    autoBalance=mix.balance,gainDb=mix.gainDb,agc=mix.agc,gateMode=mix.gate,exact=true))
                success=true
            }catch(e:Exception){
                final.delete()
                note("Rotation clip ${index+1}: export failed; original video kept (${e.javaClass.simpleName})")
                val rescue=File(dir,"${clipId}_screen.mp4")
                if(clip.file!=rescue)runCatching{clip.file.copyTo(rescue,overwrite=false);video=rescue}
            }finally{filtered.delete()}
            if(autoGallery)runCatching{
                uri=GalleryExport.saveVideoNamed(context,video,RecordingTracksStore.galleryName(clipId)).toString()
            }.onFailure{note("Rotation clip ${index+1}: gallery unavailable; kept in app")}
            if(success&&video!=clip.file)clip.file.delete()
            if(uri!=null)video.delete()
            out.add(RotationSaved(video.takeIf{uri==null},uri,raw,voice,game,success))
            note("Rotation clip ${index+1}/${clips.size}: ${clip.width}x${clip.height}, ${clip.durationUs/1000} ms, exported=$success")
            progress((index+1f)/clips.size)
        }
        if(out.isNotEmpty()&&out.all{it.success})listOfNotNull(source.raw,source.treated,source.game,source.call).distinct().forEach{it.delete()}
        return out
    }
}
