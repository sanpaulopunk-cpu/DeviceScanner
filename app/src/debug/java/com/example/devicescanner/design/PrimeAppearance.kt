package com.example.devicescanner.design

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.devicescanner.R
import com.example.devicescanner.data.Updater
import androidx.appcompat.app.AppCompatActivity

/** PRIME pilot styling and one-tap update check via the version badge. */
class PrimeAppearance : Application(), Application.ActivityLifecycleCallbacks {
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityResumed(activity: Activity) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (root.getTag(R.id.prime_styled) != null) return
        val appearance = ScreenAppearance(root, activity.javaClass.simpleName)
        root.setTag(R.id.prime_styled, appearance)
        appearance.start {
            if (activity is AppCompatActivity) Updater.check(activity, manual = true)
        }
    }
    override fun onActivityDestroyed(activity: Activity) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        (root.getTag(R.id.prime_styled) as? ScreenAppearance)?.stop()
    }
    override fun onActivityCreated(a: Activity, state: Bundle?) {}
    override fun onActivityPaused(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, state: Bundle) {}
    override fun onActivityStarted(a: Activity) {}
    override fun onActivityStopped(a: Activity) {}
}

private class ScreenAppearance(private val root: ViewGroup, private val screen: String) :
    ViewTreeObserver.OnGlobalLayoutListener {
    private val context = root.context
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
    private fun color(id: Int) = ContextCompat.getColor(context,id)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val fill = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private var dynamic: LinearLayout? = null
    private var header: TextView? = null
    private var scrolling: ScrollView? = null

    fun start(checkForUpdate: () -> Unit) {
        val content = root.getChildAt(0) ?: return
        when (screen) {
            "HubActivity" -> {
                val center = (content as? LinearLayout)?.getChildAt(0) as? FrameLayout ?: return
                val start = center.getChildAt(0) as? Button ?: return
                // Keep the original start action and the version badge.
                center.addView(hero(context.getString(R.string.prime_title)), FrameLayout.LayoutParams(fill,wrap,Gravity.CENTER).apply {
                    bottomMargin = dp(78)
                })
                start.layoutParams = FrameLayout.LayoutParams(fill,wrap,Gravity.CENTER).apply { topMargin=dp(114) }
                styleButton(start,true)
            }
            "MenuActivity" -> {
                val box=content as? LinearLayout ?: return
                box.setPadding(dp(18),dp(26),dp(18),dp(16))
                (box.getChildAt(0) as? TextView)?.let { decorateHero(it) }
                for(i in 1 until box.childCount) {
                    val b=box.getChildAt(i) as? Button ?: continue
                    b.layoutParams=LinearLayout.LayoutParams(fill,wrap).apply { topMargin=dp(14) }
                    styleButton(b, i==2)
                }
            }
            "MainActivity" -> {
                header=content.findViewById(R.id.tvTitle)
                for(i in 0 until root.childCount) {
                    val view=root.getChildAt(i)
                    if(view is ScrollView) {
                        scrolling=view
                        view.clipToPadding=true
                        view.setPadding(dp(4),dp(65),dp(4),dp(112))
                        dynamic=view.getChildAt(0) as? LinearLayout
                    } else if(view is Button) {
                        view.maxWidth=dp(140)
                        view.maxLines=2
                        view.ellipsize=TextUtils.TruncateAt.END
                        view.backgroundTintList=null
                        view.setBackgroundResource(R.drawable.prime_camera)
                        view.setTextColor(Color.WHITE)
                        (view.layoutParams as? FrameLayout.LayoutParams)?.let {
                            it.topMargin=dp(56)
                            view.layoutParams=it
                        }
                    }
                }
            }
            "PrinterActivity" -> {
                val box=content as? LinearLayout ?: return
                (box.getChildAt(0) as? TextView)?.apply {
                    setBackgroundResource(R.drawable.prime_soft)
                    setTextColor(color(R.color.accent))
                    typeface=medium
                    setPadding(dp(15),dp(14),dp(15),dp(14))
                }
                val scroll=box.getChildAt(1) as? ScrollView
                dynamic=scroll?.getChildAt(0) as? LinearLayout
            }
            "GenerationNamesActivity","ExceptionFlatsActivity","GenerationParamsActivity",
            "TypicalGroupsActivity","UniqueGroupsActivity" -> {
                content.setBackgroundColor(color(R.color.bg))
                wizard(content)
            }
        }
        if(screen=="MainActivity"||screen=="HubActivity") {
            for(i in 0 until root.childCount) {
                val chip=root.getChildAt(i)
                if(chip is TextView && chip !is Button && chip.text.startsWith("v")) {
                    chip.contentDescription = "Проверить обновления PRIME ПНР. Версия " + chip.text
                    chip.setOnClickListener { checkForUpdate() }
                    chip.setBackgroundResource(R.drawable.prime_soft)
                    chip.setTextColor(color(R.color.accent))
                    chip.setPadding(dp(9),dp(5),dp(9),dp(5))
                }
            }
        }
        if(dynamic!=null) {
            root.viewTreeObserver.addOnGlobalLayoutListener(this)
            onGlobalLayout()
        }
    }

    private fun hero(label: String) = TextView(context).also {
        it.text=label
        decorateHero(it)
    }
    private fun decorateHero(v: TextView) {
        v.setBackgroundResource(R.drawable.prime_hero)
        v.setTextColor(Color.WHITE)
        v.textSize=22f
        v.typeface=medium
        v.gravity=Gravity.CENTER_VERTICAL or Gravity.START
        v.setPadding(dp(18),dp(14),dp(12),dp(14))
        v.minHeight=dp(116)
        v.compoundDrawablePadding=dp(5)
        if(context.resources.configuration.screenWidthDp>=360)
            v.setCompoundDrawablesRelativeWithIntrinsicBounds(0,0,R.drawable.prime_skyline,0)
    }
    private fun styleButton(b: Button,primary: Boolean=false) {
        b.isAllCaps=false
        b.backgroundTintList=null
        b.setBackgroundResource(if(primary) R.drawable.prime_primary else R.drawable.prime_card)
        b.setTextColor(color(if(primary) R.color.primeOnFill else R.color.textPrimary))
        b.typeface=medium
        b.minHeight=dp(52)
        b.textSize=16f
        b.setPadding(dp(14),dp(13),dp(14),dp(13))
    }
    private fun wizard(view: View) {
        when (view) {
            is EditText -> {
                view.backgroundTintList=null
                view.setBackgroundResource(R.drawable.prime_field)
                view.setTextColor(color(R.color.textPrimary))
                view.setHintTextColor(color(R.color.textSecondary))
                view.setPadding(dp(14),dp(12),dp(14),dp(12))
            }
            is CompoundButton -> return
            is Button -> styleButton(view,view.id==R.id.btnNext||view.id==R.id.btnNextTypical||
                view.id==R.id.btnGenerate||screen=="ExceptionFlatsActivity"||screen=="GenerationNamesActivity")
            is TextView -> if(view.background==null) view.setTextColor(color(R.color.textPrimary))
            is ViewGroup -> for(i in 0 until view.childCount) wizard(view.getChildAt(i))
        }
    }
    override fun onGlobalLayout() {
        val list=dynamic ?: return
        header?.let {
            val label=if(scrolling?.visibility==View.VISIBLE) context.getString(R.string.prime_title) else "Сканирование"
            if(it.text.toString()!=label)it.text=label
        }
        if(!list.isShown)return
        // New rows are created programmatically whenever a folder changes.
        for(i in 0 until list.childCount) {
            val item=list.getChildAt(i)
            if(item.getTag(R.id.prime_styled)!=null)continue
            item.setTag(R.id.prime_styled,true)
            when {
                screen=="PrinterActivity" && item is Button && item !is CompoundButton -> styleButton(item)
                screen=="MainActivity" && item is LinearLayout -> {
                    val primary=item.getChildAt(0) as? Button ?: continue
                    val create=primary.text.startsWith("＋")
                    val back=primary.text.startsWith("←")
                    styleButton(primary,create)
                    if(!create)primary.gravity=Gravity.CENTER_VERTICAL or Gravity.START
                    if(back || item.id == R.id.import_sites || primary.text.toString()=="Сервер ПНР"){
                        primary.setBackgroundResource(R.drawable.prime_soft)
                        primary.setTextColor(color(R.color.accent))
                    }
                    val more=item.getChildAt(1) as? Button
                    val icon=when {
                        item.id == R.id.import_sites -> R.drawable.prime_import
                        primary.text.toString()=="Сервер ПНР" -> R.drawable.prime_server
                        more!=null && primary.text.contains("занято слотов") -> R.drawable.prime_panel
                        more!=null -> R.drawable.prime_house
                        else -> 0
                    }
                    if(icon!=0) {
                        primary.compoundDrawablePadding=dp(12)
                        primary.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,0,0,0)
                    }
                    more?.apply {
                        backgroundTintList=null
                        setBackgroundResource(R.drawable.prime_card)
                        setTextColor(color(R.color.accent))
                        contentDescription="Действия · "+primary.text
                        setPadding(0,0,0,0)
                        layoutParams=layoutParams.apply { width=dp(48) }
                    }
                }
                screen=="MainActivity" && item is TextView -> {
                    item.setTextColor(color(R.color.textPrimary))
                    item.typeface=medium
                    item.textSize=20f
                    item.setPadding(dp(14),dp(18),dp(14),dp(6))
                }
            }
        }
    }
    fun stop(){
        if(root.viewTreeObserver.isAlive)root.viewTreeObserver.removeOnGlobalLayoutListener(this)
    }
}
