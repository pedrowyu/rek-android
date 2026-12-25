package com.poise.android.rek
import org.junit.Assert.*
import org.junit.Test
import java.io.File
class RotationWindowsTest {
    @Test fun clipsRebaseMuteIntervalsAndGains(){
        assertEquals(listOf(MuteInterval(0,200_000),MuteInterval(400_000,500_000)),
            RotationWindows.mutes(listOf(MuteInterval(800_000,1_200_000),MuteInterval(1_400_000,2_000_000)),1_000_000,1_500_000))
        assertEquals(listOf(GainPoint(0,0.5f),GainPoint(250_000,1f)),
            RotationWindows.gains(listOf(GainPoint(0,1f),GainPoint(500_000,0.5f),GainPoint(1_250_000,1f)),1_000_000,1_500_000))
        assertEquals(24_480L,RotationWindows.firstSample(1_000_000,500_000,48_000,480))
    }
    @Test fun audioSlicesUseNativeClipTimeline(){
        val dir=java.nio.file.Files.createTempDirectory("rotation-test").toFile()
        try{
            val src=File(dir,"source.wav")
            WavFiles.placeholder(src)
            java.io.FileOutputStream(src,true).use{it.write(byteArrayOf(1,0,2,0,3,0,4,0,5,0,6,0))}
            WavFiles.patch(src,4)
            val clip=ScreenClip(File(dir,"video.mp4"),500_000,1_000_000,2340,1080)
            val dest=File(dir,"clip.wav")
            assertEquals(dest,RotationWindows.slice(src,0,0,clip,4,dest))
            assertEquals(listOf<Byte>(3,0,4,0,5,0,6,0),dest.readBytes().drop(44))
        }finally{dir.deleteRecursively()}
    }
}
