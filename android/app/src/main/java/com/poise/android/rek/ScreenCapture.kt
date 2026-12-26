package com.poise.android.rek

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.MediaExtractor
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** One authorized projection; new MP4s at portrait/landscape transitions. */
data class VideoSettings(val resolution:Int=1080,val fps:Int=30,val bitrateMbps:Int=8,
                         val codec:String="H264",val autoRotate:Boolean=false,
                         val orientation:String=if(autoRotate) "AUTO" else "START")
internal data class ScreenClip(val file:File,val startUs:Long,val durationUs:Long,val width:Int,val height:Int)

class ScreenCapture(private val context:Context,private val projection:MediaProjection,
                    private val file:File,private val settings:VideoSettings=VideoSettings()) {
    private var recorder:MediaRecorder?=null
    private var display:VirtualDisplay?=null
    private var started=false
    private var pausedAtNs=0L
    private var pausedTotalNs=0L
    private var segmentStartUs=0L
    private var activeFile:File?=null
    private var width=0
    private var height=0
    private var density=0
    private var nextPart=0
    private val clips=mutableListOf<ScreenClip>()
    private val capturedSize=AtomicReference<Pair<Int,Int>?>(null)
    private var pendingSize:Pair<Int,Int>?=null
    private var pendingSince=0L
    private var lastPoll=0L
    private var autoDisabled=false
    private var callbackRegistered=false
    var rotationWarning:String?=null
        private set
    var startedNs=0L
        private set

    private val resizeCallback=object:MediaProjection.Callback(){
        override fun onCapturedContentResize(width:Int,height:Int){
            if(width>0&&height>0)capturedSize.set(width to height)
        }
    }
    @Suppress("DEPRECATION")
    private fun metrics():DisplayMetrics=DisplayMetrics().also{
        context.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(it)
    }
    fun start(){
        val m=metrics()
        density=m.densityDpi
        val(w,h)=VideoResolution.recordingDimensions(m.widthPixels,m.heightPixels,settings.resolution,settings.orientation)
        if(settings.autoRotate&&settings.orientation=="AUTO"&&Build.VERSION.SDK_INT>=34){
            projection.registerCallback(resizeCallback,Handler(Looper.getMainLooper()))
            callbackRegistered=true
        }
        startSegment(w,h,file)
    }
    private fun startSegment(w:Int,h:Int,target:File){
        val fps=settings.fps.coerceIn(24,60)
        val bitrate=settings.bitrateMbps.coerceIn(2,24)*1_000_000
        val mime=if(settings.codec=="H265")MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val supported=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any{codec->
            codec.isEncoder&&codec.supportedTypes.any{it.equals(mime,true)}&&runCatching{
                val caps=codec.getCapabilitiesForType(mime).videoCapabilities
                caps.areSizeAndRateSupported(w,h,fps.toDouble())&&caps.bitrateRange.contains(bitrate)
            }.getOrDefault(false)
        }
        check(supported){"Unsupported video size: ${w}x${h}, $fps FPS"}
        val r=if(Build.VERSION.SDK_INT>=31)MediaRecorder(context)else MediaRecorder()
        try{
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setVideoEncoder(if(settings.codec=="H265")MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
            r.setVideoSize(w,h);r.setVideoFrameRate(fps);r.setVideoEncodingBitRate(bitrate)
            r.setOutputFile(target.absolutePath);r.prepare()
            val vd=display
            if(vd==null){
                check(startedNs==0L){"Cannot recreate an existing projection"}
                display=checkNotNull(projection.createVirtualDisplay("REK screen",w,h,density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,r.surface,null,null))
            }else{
                vd.resize(w,h,density)
                vd.setSurface(r.surface)
            }
            r.start()
            val now=SystemClock.elapsedRealtimeNanos()
            if(startedNs==0L)startedNs=now
            segmentStartUs=((now-startedNs-pausedTotalNs)/1000L).coerceAtLeast(0)
            recorder=r;activeFile=target;width=w;height=h;started=true
        }catch(t:Throwable){
            runCatching{display?.setSurface(null)}
            runCatching{r.release()}
            target.delete()
            throw t
        }
    }
    private fun timelineUs():Long{
        val now=SystemClock.elapsedRealtimeNanos()
        val pausedNow=if(pausedAtNs>0L)now-pausedAtNs else 0L
        return ((now-startedNs-pausedTotalNs-pausedNow)/1000L).coerceAtLeast(0)
    }
    private fun finishSegment(){
        val r=recorder?:return
        val target=activeFile
        val elapsed=(timelineUs()-segmentStartUs).coerceAtLeast(0L)
        val valid=runCatching{r.stop()}.isSuccess
        runCatching{display?.setSurface(null)}
        runCatching{r.release()}
        recorder=null;activeFile=null;started=false
        if(target==null)return
        val duration=if(valid&&target.length()>0L)videoDurationUs(target)else 0L
        if(duration>0L)clips.add(ScreenClip(target,segmentStartUs,duration,width,height))
        else if(valid&&elapsed>0L&&target.length()>0L)clips.add(ScreenClip(target,segmentStartUs,elapsed,width,height))
        else{target.delete();rotationWarning="A video segment could not be finalized"}
    }
    private fun videoDurationUs(target:File):Long=runCatching{
        val ex=MediaExtractor()
        try{
            ex.setDataSource(target.absolutePath)
            val vf=(0 until ex.trackCount).map{ex.getTrackFormat(it)}
                .first{it.getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}
            if(vf.containsKey(MediaFormat.KEY_DURATION))vf.getLong(MediaFormat.KEY_DURATION)else 0L
        }finally{ex.release()}
    }.getOrDefault(0L)
    private fun partFile():File{
        nextPart++
        return File(file.parentFile,file.nameWithoutExtension+"_part"+nextPart+"_capture.mp4")
    }
    /** Called on capture worker; reuse the display rather than requesting a new projection. */
    internal fun pollRotation(nowMs:Long):String?{
        if(!settings.autoRotate||settings.orientation!="AUTO"||autoDisabled||!started||pausedAtNs!=0L||nowMs-lastPoll<150L)return null
        lastPoll=nowMs
        val m=metrics()
        val size=capturedSize.get()?:(m.widthPixels to m.heightPixels)
        if(size.first==size.second||(size.first>size.second)==(width>height)){
            pendingSize=null;return null
        }
        if(pendingSize!=size){pendingSize=size;pendingSince=nowMs;return null}
        if(nowMs-pendingSince<350L||timelineUs()-segmentStartUs<1_000_000L)return null
        pendingSize=null
        val(w,h)=VideoResolution.dimensions(size.first,size.second,settings.resolution)
        val oldW=width;val oldH=height
        finishSegment()
        return try{
            startSegment(w,h,partFile())
            "Rotation: ${oldW}x${oldH} -> ${w}x${h}; new native MP4"
        }catch(e:Exception){
            autoDisabled=true
            rotationWarning="Rotation encoder unavailable: "+e.javaClass.simpleName
            startSegment(oldW,oldH,partFile())
            rotationWarning
        }
    }
    fun pause(){check(started);recorder?.pause();pausedAtNs=SystemClock.elapsedRealtimeNanos()}
    fun resume(){
        check(started);recorder?.resume()
        if(pausedAtNs>0L)pausedTotalNs+=SystemClock.elapsedRealtimeNanos()-pausedAtNs
        pausedAtNs=0L
    }
    internal fun finishSegments():List<ScreenClip>{
        try{finishSegment()}finally{
            runCatching{display?.release()};display=null
            if(callbackRegistered)runCatching{projection.unregisterCallback(resizeCallback)}
            callbackRegistered=false
        }
        return clips.toList()
    }
    fun finish():File?=finishSegments().singleOrNull()?.file
}
