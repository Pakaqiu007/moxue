package com.allient.folio

import android.database.sqlite.SQLiteDatabase
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal data class FocusTarget(
    val id:String, val subject:String, val topic:String, val method:String, val cause:String,
    val rank:FocusRules.Rank, val revision:Long
) {
    val steps get()=FocusRules.steps(cause,rank.wins)
    val label get()=listOf(subject,topic,method,cause).filter(String::isNotBlank).distinct().joinToString(" · ")
    val key get()=id+"|"+cause+"|"+topic+"|"+revision
    fun json()=jo("id" to id,"key" to key,"topic" to topic,"subject" to subject,"method" to method,
        "cause" to cause,"active" to rank.active,"reason" to rank.reason,"steps" to JSONArray(steps))
}

/** Never load answers, handwriting, or image payloads to rank the whole library. */
internal class FocusLibrary(private val db:SQLiteDatabase) {
    fun targets(today:Int=studyToday()):List<FocusTarget>{
        val zone=ZoneId.systemDefault()
        fun day(ms:Long)=if(ms<=0)today else Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay().toInt()
        data class Group(val subject:String,val topic:String,val method:String,val cause:String,val secondary:Boolean)
        data class Source(val id:String,val rev:Long,val seed:FocusRules.Fact,val mixed:Boolean)
        val groups=linkedMapOf<Group,MutableList<Source>>()
        val facts=mutableMapOf<String,MutableList<FocusRules.Fact>>()
        db.rawQuery("""SELECT m.card_id,m.fields,MAX(e.id),MIN(CASE WHEN e.at>0 THEN e.at END)
            FROM card_meta m JOIN card_events e ON m.card_id=e.card_id GROUP BY m.card_id""",null).use { c->
            while(c.moveToNext()){
                val id=c.getString(0)
                val m=JSONObject(c.getString(1))
                val main=m.activeCause()
                if(main !in FocusRules.weights)continue
                val secondary=m.optString("minor").takeIf { it!=main && it in FocusRules.weights }
                val method=practiceLabel(m.optString("method")).orEmpty()
                // One specific first error must not mark every other topic on a multi-step page.
                val first=m.optString("firstTopic").takeIf { m.optString("cause").isEmpty() && practiceLabel(it)!=null }
                val topics=(first ?: m.optString("tags")).split('·',',','、','，',';','；','\n')
                    .mapNotNull(::practiceLabel).distinct().take(8).ifEmpty {
                        listOfNotNull(
                            practiceLabel(m.optString("problemType"))
                                ?: method.takeIf { it.isNotEmpty() }
                                ?: practiceLabel(m.optString("section"))
                        )
                    }
                if(topics.isEmpty())continue
                val subject=practiceLabel(m.optString("subject")).orEmpty()
                val aid=m.optString("aid") in FocusRules.stages.subList(1,5)
                val seed=FocusRules.Fact(id,day(c.getLong(3)),"seed",form=if(aid)"help" else "",automatic=m.optString("cause").isEmpty())
                for(topic in topics)for(cause in listOfNotNull(main,secondary)){
                    val group=Group(subject,topic,method,cause,cause!=main)
                    groups.getOrPut(group){mutableListOf()}.add(Source(id,c.getLong(2),seed,secondary!=null))
                }
                facts[id]=mutableListOf(seed)
            }
        }
        if(facts.isEmpty())return emptyList()
        db.rawQuery("""SELECT e.card_id,e.at,e.kind,e.result,e.paper_id,e.item_index,i.item
            FROM card_events e LEFT JOIN deck_items i ON e.card_id=i.card_id AND e.paper_id=i.paper_id
            AND e.item_index=i.position WHERE e.kind IN ('self','checked','help') ORDER BY e.id""",null).use { c->
            while(c.moveToNext()){
                val id=c.getString(0)
                val events=facts[id]?:continue
                val item=c.getString(6)?.let(::JSONObject)
                events.add(FocusRules.Fact(id,day(c.getLong(1)),c.getString(2),c.getString(3),
                    item?.optString("step").orEmpty(),c.getString(4)+"/"+c.getInt(5),item?.optString("cause").orEmpty(),
                    item?.optString("topic").orEmpty(),item?.optString("method").orEmpty()))
            }
        }
        return groups.map { (group,cards)->
            val source=cards.maxBy { it.rev }
            val relevant=cards.flatMap { s->facts.getValue(s.id).filter {
                it.cause.isEmpty() || (it.cause==group.cause && it.topic==group.topic && it.method==group.method)
            }}
            val rank=FocusRules.rank(group.cause,relevant,today,group.secondary,cards.all{it.mixed})
            FocusTarget(source.id,group.subject,group.topic,group.method,group.cause,rank,source.rev)
        }.sortedWith(compareByDescending<FocusTarget>{it.rank.active}.thenByDescending{it.rank.score}.thenBy{it.key})
    }

    fun known():Set<String> = buildSet {
        db.rawQuery("SELECT item FROM deck_items WHERE card_id<>''",null).use { c->
            while(c.moveToNext())add(FocusRules.fingerprint(JSONObject(c.getString(0)).optString("question")))
        }
        db.rawQuery("SELECT title FROM cards",null).use { c->while(c.moveToNext())add(FocusRules.fingerprint(c.getString(0).orEmpty())) }
    }
}

internal fun focusSelection(all:List<FocusTarget>, keys:List<String>):List<FocusTarget>{
    require(keys.size in 1..3 && keys.toSet().size==keys.size)
    val index=all.associateBy { it.key }
    return keys.map { index[it]?:throw DeckCauseChanged() }
}
