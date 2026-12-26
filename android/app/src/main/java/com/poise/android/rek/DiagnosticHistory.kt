package com.poise.android.rek
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Bounded local technical reports; no recording content. */
internal object DiagnosticHistory {
    data class Entry(val timeMs:Long,val report:String)
    private const val LIMIT=10
    private fun prefs(context:Context)=context.getSharedPreferences("rek_diagnostic_history",Context.MODE_PRIVATE)
    @Synchronized fun read(context:Context):List<Entry> = runCatching{
        val array=JSONArray(prefs(context).getString("reports","[]")?:"[]")
        (0 until minOf(array.length(),LIMIT)).mapNotNull{index->
            val item=array.optJSONObject(index)?:return@mapNotNull null
            val report=item.optString("report")
            if(report.isBlank())null else Entry(item.optLong("timeMs"),report)
        }
    }.getOrDefault(emptyList())
    @Synchronized fun save(context:Context,report:String){
        if(report.isBlank())return
        val array=JSONArray()
        (listOf(Entry(System.currentTimeMillis(),report))+read(context)).take(LIMIT).forEach{
            array.put(JSONObject().put("timeMs",it.timeMs).put("report",it.report))
        }
        prefs(context).edit().putString("reports",array.toString()).commit()
    }
}
