package com.yunsmall.usbipdcpp

import android.content.Context
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.provider.Settings
import android.view.*
import android.widget.Toast
import kotlin.math.*

/** A small independent window so switching to the file manager leaves a drop target. */
class DropSeal(private val activity: MainActivity, private val service: () -> UsbService?) {
    private val wm = activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = activity.getSharedPreferences("drop_seal", Context.MODE_PRIVATE)
    private val size = (74 * activity.resources.displayMetrics.density).roundToInt()
    private val params = WindowManager.LayoutParams(size,size,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.LEFT }
    private var icon: SealView? = null
    private var percent: Int? = null
    private inner class SealView : View(activity) {
        val idle = activity.assets.open("workbench/idle.png").use { BitmapFactory.decodeStream(it) }
        val over = activity.assets.open("workbench/over.png").use { BitmapFactory.decodeStream(it) }
        val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        var hover = false
        override fun onDraw(canvas: Canvas) {
            val side = width.toFloat()
            brush.style = Paint.Style.FILL
            canvas.drawBitmap(if (hover) over else idle,null,Rect(0,0,width,height),brush)
            percent?.takeUnless { hover }?.let {
                brush.color = Color.rgb(200,244,89); brush.style=Paint.Style.STROKE; brush.strokeWidth=side*0.04f
                canvas.drawArc(RectF(side*9.2f/84,side*8.2f/84,side*74.8f/84,side*73.8f/84),-90f,it*3.6f,false,brush)
                brush.color=Color.WHITE
            }
        }
        override fun performClick(): Boolean { super.performClick(); activity.pickFromSeal(); return true }
    }
    fun updateProgress(message: String) {
        percent = transferPercent(message)
        icon?.invalidate()
    }
    fun request() {
        if (Settings.canDrawOverlays(activity)) { show(); return }
        try { activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+activity.packageName))) }
        catch (_: android.content.ActivityNotFoundException) { toast("请在系统设置中允许远程工作台显示悬浮窗") }
    }
    fun resume() {
        if (Settings.canDrawOverlays(activity)) show()
        else close()
    }
    private fun toast(text: String) = Toast.makeText(activity,text,Toast.LENGTH_SHORT).show()
    fun drop(view: View, event: DragEvent): Boolean {
        val seal=view as? SealView
        when(event.action) {
            DragEvent.ACTION_DRAG_STARTED -> return event.clipDescription?.mimeTypeCount?.let { it>0 } == true
            DragEvent.ACTION_DRAG_ENTERED -> seal?.hover=true
            DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> seal?.hover=false
            DragEvent.ACTION_DROP -> {
                seal?.hover=false
                val clip=event.clipData ?: return false
                val uris=(0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.filter { it.scheme=="content" }.distinct()
                if (uris.isEmpty()) { toast("请拖入文件"); return false }
                val sender=service()
                if (sender==null || !sender.state.value.filesConnected) { toast("请先在工作台连接电脑"); return false }
                val grant=activity.requestDragAndDropPermissions(event)
                sender.sendFiles(uris) { grant?.release() }
            }
        }
        seal?.invalidate(); return true
    }
    private fun show() {
        if(icon!=null) return
        val v=SealView(); v.contentDescription="同步圆章，拖入文件发送，点按选择文件"
        val metrics=activity.resources.displayMetrics
        fun move(x:Int,y:Int) {
            params.x=x.coerceIn(0,max(0,metrics.widthPixels-size))
            params.y=y.coerceIn(0,max(0,metrics.heightPixels-size))
        }
        move(prefs.getInt("x",metrics.widthPixels-size),prefs.getInt("y",metrics.heightPixels/2))
        var startX=0f; var startY=0f; var ox=0; var oy=0; var moved=false
        val slop=ViewConfiguration.get(activity).scaledTouchSlop
        v.setOnTouchListener { _,e ->
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {startX=e.rawX;startY=e.rawY;ox=params.x;oy=params.y;moved=false}
                MotionEvent.ACTION_MOVE -> {val dx=e.rawX-startX;val dy=e.rawY-startY
                    if(abs(dx)>slop || abs(dy)>slop) moved=true
                    if(moved){move(ox+dx.roundToInt(),oy+dy.roundToInt());wm.updateViewLayout(v,params)}}
                MotionEvent.ACTION_UP -> if(moved) prefs.edit().putInt("x",params.x).putInt("y",params.y).apply() else v.performClick()
            };true
        }
        v.setOnDragListener(::drop)
        try { wm.addView(v,params); icon=v } catch (_: WindowManager.BadTokenException) { toast("当前系统未允许显示悬浮圆章") }
        catch (_: SecurityException) { toast("当前系统未允许显示悬浮圆章") }
    }
    fun close() { icon?.let { wm.removeViewImmediate(it) }; icon=null }
}
fun transferPercent(message:String):Int? {
    val match=Regex("(\\d+)\\s*/\\s*(\\d+)\\s*字节").find(message) ?: return null
    val total=match.groupValues[2].toDoubleOrNull() ?: return null
    return if(total>0) (100*match.groupValues[1].toDouble()/total).toInt().coerceIn(0,100) else null
}
