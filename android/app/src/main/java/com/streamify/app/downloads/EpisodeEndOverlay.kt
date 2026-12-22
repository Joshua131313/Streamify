package com.streamify.app.downloads

import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/** No credit markers are supplied by our sources. This is an offer, never an early automatic skip. */
internal fun episodeEndOffer(position:Double,duration:Double):Boolean =
    position.isFinite() && duration.isFinite() && duration>=300 && position>=duration-(duration*.05).coerceIn(30.0,90.0)

class EpisodeEndOverlay internal constructor(private val activity:Activity,private val state:EpisodeAutoplayState,private val play:()->Unit) {
    constructor(activity:Activity,play:()->Unit):this(activity,EpisodeAutoplayState(),play)
    private val density=activity.resources.displayMetrics.density
    private fun dp(n:Int)=(n*density).toInt()
    private val host=activity.window.decorView as ViewGroup
    private var fill=0f
    private var animator:android.animation.ValueAnimator?=null
    private var fillTarget=0f
    private val row=LinearLayout(activity).apply {gravity=Gravity.CENTER_VERTICAL;visibility=View.GONE}
    private val next=object:TextView(activity) {
        override fun onDraw(canvas:android.graphics.Canvas) {
            if(fill>0) {val paint=android.graphics.Paint().apply {color=Color.WHITE};canvas.drawRect(0f,0f,width*fill,height.toFloat(),paint)}
            super.onDraw(canvas)
        }
    }
    init {
        fun style(view:TextView,label:String,primary:Boolean) {
            view.text=label;view.textSize=16f;view.gravity=Gravity.CENTER;view.setTextColor(if(primary) Color.BLACK else Color.WHITE)
            view.setPadding(dp(18),0,dp(18),0)
            view.background=android.graphics.drawable.GradientDrawable().apply {setColor(if(primary) 0xFFDADADA.toInt() else 0xA6333333.toInt());cornerRadius=dp(5).toFloat()}
            view.clipToOutline=true
        }
        val credits=TextView(activity);style(credits,"Watch Credits",false)
        credits.setOnClickListener {credits.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);state.watchCredits();row.visibility=View.GONE}
        row.addView(credits,LinearLayout.LayoutParams(-2,dp(48)))
        style(next,"▶  Next Episode",true);next.contentDescription="Play next episode"
        next.setOnClickListener {next.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);launch()}
        row.addView(next,LinearLayout.LayoutParams(-2,dp(48)).apply {marginStart=dp(10)})
        host.addView(row,FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.END).apply {setMargins(dp(20),0,dp(28),dp(28))})
    }
    private fun launch() {if(state.claimAdvance()) {row.visibility=View.GONE;play()}}
    fun cancelFromVideoTap():Boolean {
        if(row.visibility!=View.VISIBLE || state.launched) return false
        state.cancelAutomaticPlayback();animator?.cancel();fill=0f;fillTarget=0f;next.invalidate()
        next.text="▶  Next Episode";next.contentDescription="Play next episode"
        return true
    }
    fun update(position:Double,duration:Double,ended:Boolean,hidden:Boolean,controls:Boolean=false) {
        val now=android.os.SystemClock.elapsedRealtime()
        val offered=ended || episodeEndOffer(position,duration)
        val visible=!hidden && !state.dismissed && !state.launched && offered
        row.visibility=if(visible) View.VISIBLE else View.GONE
        (row.layoutParams as FrameLayout.LayoutParams).bottomMargin=dp(if(controls) 118 else 28)
        row.requestLayout();row.bringToFront()
        val due=state.update(now,offered,ended,visible,(activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED)==true)
        val automatic=ended && visible && !state.cancelled
        next.text=if(automatic) "▶  Next Episode · ${state.remainingSeconds}s" else "▶  Next Episode"
        next.contentDescription=if(automatic) "Next episode playing in ${state.remainingSeconds} seconds" else "Play next episode"
        val target=state.progress
        if(target!=fillTarget) {
            fillTarget=target;animator?.cancel()
            animator=android.animation.ValueAnimator.ofFloat(fill,target).apply {this.duration=250L;addUpdateListener {fill=it.animatedValue as Float;next.invalidate()};start()}
        }
        if(due) launch()
    }
    fun close() {state.suspendPresentation();animator?.cancel();host.removeView(row)}
}
