package com.allient.folio

import java.text.Normalizer
import kotlin.math.pow

/** Self-reports and lower-weight evidence from a correction. Initial scheduling heuristics, never a probability of mastery. */
internal object FocusRules {
    val quickCauses = listOf("思路卡壳", "公式记混", "审题漏条件", "步骤跳步", "符号/计算粗心")
    val weights = linkedMapOf(
        "思路卡壳" to 4.9, "公式记混" to 4.3, "步骤跳步" to 2.8, "审题漏条件" to 2.4, "符号/计算粗心" to 1.3,
        "没方向" to 5.0, "没想到方法" to 4.8, "选错方法" to 4.6, "概念不清" to 4.4,
        "推理或方向错" to 3.7, "会方法但执行错" to 2.5, "审题遗漏" to 2.0, "计算失误" to 1.25, "抄写笔误" to 1.0,
    ) + CorrectionMemory.weights
    val stages = listOf("未求助","动笔前看提示","选方法时求助","中途看提示","看过解析","记不清")
    val causes = weights.keys + listOf("说不准","识别不清")
    fun steps(cause:String, wins:Int):List<String> = when {
        cause in listOf("符号/计算粗心","计算失误","抄写笔误") -> listOf("短练")
        wins>0 -> listOf("独立迁移")
        cause in listOf("思路卡壳","没方向","没想到方法","选错方法") -> listOf("辨认线索","选择方法","独立迁移")
        else -> listOf("关键一步","独立迁移")
    }
    fun fingerprint(question:String) = Normalizer.normalize(question, Normalizer.Form.NFKC)
        .lowercase().filterNot { it.isWhitespace() || it in "。，、,?.？$\\{}" }.replace('−','-')
    data class Fact(val card:String, val day:Int, val kind:String, val result:String="", val form:String="",
                    val attempt:String="",val cause:String="",val topic:String="",val method:String="",val automatic:Boolean=false)
    data class Rank(val score:Double,val wins:Int,val active:Boolean,val reason:String)
    fun rank(cause:String, facts:List<Fact>, today:Int, secondary:Boolean=false, mixed:Boolean=false):Rank {
        var mass=0.0
        var last=0
        var lastPass:Int?=null
        var wins=0
        var help=0
        var self=0
        var familiar=0
        var wrong=0
        val cards=mutableSetOf<String>()
        val days=mutableSetOf<Int>()
        val used=mutableSetOf<String>()
        val familiarItems=mutableSetOf<String>()
        val share=if(secondary) .2 else if(mixed) .8 else 1.0
        for (f in facts.filter { it.day<=today }.sortedBy { it.day }) {
            val repeated=f.attempt.isNotBlank() && !familiarItems.add(f.attempt)
            when(f.kind) {
                "seed" -> {
                    if(!cards.add(f.card)) continue
                    mass=(mass*.5.pow((f.day-last).coerceAtLeast(0)/35.0)+
                        share*(if(f.automatic) .65 else 1.0)*(if(days.add(f.day)) 1.0 else .55)*(if(f.form=="help") .7 else 1.0)).coerceAtMost(4.0)
                    last=f.day
                    if(f.form=="help") help++
                    wins=0
                }
                "help" -> help++
                "self" -> self++
                "checked" -> {
                    if(f.card !in cards) continue
                    if(f.result=="wrong") {
                        if(!used.add("loss:"+f.card+":"+f.day)) continue
                        mass=(mass*.5.pow((f.day-last)/35.0)+.35*share).coerceAtMost(4.0)
                        last=f.day; wins=0; wrong++
                    } else if(f.result=="correct") {
                        if(f.form!="独立迁移" || f.attempt.isBlank() || repeated || lastPass==f.day) {
                            familiar++
                            continue
                        }
                        val gap=f.day-last
                        mass*=.5.pow(gap/35.0)*(if(gap>=3) .32 else if(gap>=1) .52 else .78)
                        last=f.day
                        lastPass=f.day
                        wins++
                    }
                }
            }
        }
        val age=today-last
        val observe=wins>=2 && age<7
        val score=(weights[cause]?:0.0)*mass*.5.pow(age/35.0)*(if(age>=when(wins){0->1;1->3;else->7})1.15 else 1.0)
        val reason=buildList {
            add(if(cards.size>1)"跨题复现 ${cards.size} 题" else "单题线索")
            if(facts.any { it.kind=="seed" && it.automatic }) add("含自动归类 · 已降权，可改判")
            if(secondary)add("次因")
            if(help>0)add("求助 $help 次")
            if(self>0)add("自评 $self 次未作独立通过")
            if(familiar>0)add("原题或拆步核对 $familiar 次")
            if(wrong>0)add("再练未通过 $wrong 次")
            if(wins>0)add("独立迁移 $wins 次，已降权")
            if(observe)add("间隔观察，${7-age} 天后抽查") else if(age>90)add("证据较早，待复查")
        }.joinToString(" · ")
        return Rank(score,wins,!observe && age<=90 && score>0,reason)
    }
}

/** Only canonical questions rendered here can receive an automatic numerical verdict. */
internal object ExerciseGuard {
    data class Checked(val question:String,val hint:String,val explanation:String,val answer:Int)
    fun verify(type:String,a:Int,b:Int,m:Int,y:Int):Checked {
        require(a in 2..30 && b in 1..60 && m in -1000..1000 && y in -1000..1000)
        fun identity(eq:(Int)->Boolean) = require((-1..1).all(eq))
        return when(type) {
            "cue" -> {
                require(m>0);identity { x->x*x-2*a*x+y==(x-m)*(x-m) }
                Checked("把 x² − ${2*a}x + $b 的前两项配成完全平方，需要补几？","观察一次项系数与平方展开式的关系。","补 $y 后前两项连同补数为 (x − $m)²，展开核对一次项为 −${2*a}x。",y)
            }
            "choice" -> {
                require(b-m==y)
                identity { x->x*x+2*a*x+b==(x+a)*(x+a)+y }
                Checked("求实数 x 的 x² + ${2*a}x + $b 的最小值。先在求零点和配方之间选一种直接看出下界的方法，再填最小值。","哪种改写能看出一个非负项？","选配方，补入再减去 $m，得 (x + $a)² + ($y)。x = −$a 时最小值为 $y。",y)
            }
            "rectangle" -> {
                require(m in 1 until 2*a)
                identity { x->x*(2*a-x)==y-(x-m)*(x-m) }
                Checked("用 ${4*a} 米篱笆围成一个长方形，最大面积是多少平方米？","先用一条边表示另一条边。","设一边长 x，另一边为 ${2*a} − x。面积为 $y − (x − $m)²，x = $m 时最大，等于 $y 平方米。",y)
            }
            "sum" -> {
                require(m==a && y==2*a*a)
                Checked("实数 u、v 满足 u + v = ${2*a}，求 u² + v² 的最小值。","尝试消掉一个变量。","代入 v = ${2*a} − u，原式为 2(u − $m)² + $y，最小值为 $y。",y)
            }
            "copy" -> {
                require(m==-b && y==m)
                Checked("把 $a + (−$b) 分成两个带符号的加数。只抄写第二个加数。","看清括号里的符号。","括号前是加号，第二个加数仍是 $y。",y)
            }
            "calc" -> {
                require(m==-b && y==a+m)
                Checked("只合并常数项，计算 $a + (−$b)。","比较两个数的绝对值。","$a 加上 $m 等于 $y。",y)
            }
            "force" -> {
                require(a>b && b+m==a && y==m)
                Checked("质量 1 kg 的物体水平只受向右 $a N 和向左 $b N 的力。向右为正，求水平加速度（m/s²）。","先给两个力标上方向。","合力 $a − $b = $m N。由牛顿第二定律，加速度为 $y m/s²。",y)
            }
            else -> error("unsupported")
        }
    }
}
