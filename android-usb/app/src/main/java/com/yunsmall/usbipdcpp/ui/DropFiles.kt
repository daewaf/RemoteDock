package com.yunsmall.usbipdcpp.ui

import android.content.ClipData
import android.content.ContentUris
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DropFiles(back:()->Unit) {
    val context=LocalContext.current
    val resolver=context.contentResolver
    val selected=remember { mutableStateListOf<Uri>() }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> selected.addAll(uris.filterNot(selected::contains)) }
    var files by remember { mutableStateOf(emptyList<Pair<Uri,String>>()) }
    var error by remember { mutableStateOf("") }
    val selectedFiles=selected.toList()
    LaunchedEffect(selectedFiles) {
        try {
            files=withContext(Dispatchers.IO) {
                val result=linkedMapOf<Uri,String>()
                selectedFiles.forEach { uri ->
                    resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { cursor ->
                        if(cursor.moveToFirst()) result[uri]=cursor.getString(0)
                    }
                }
                if(Build.VERSION.SDK_INT>=29){
                    val collection=MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    resolver.query(collection,arrayOf("_id",OpenableColumns.DISPLAY_NAME),
                        "relative_path=? AND is_pending=0",arrayOf("Download/RemoteDock/"),"date_added DESC, _id DESC")?.use { cursor ->
                        while(cursor.moveToNext()) result[ContentUris.withAppendedId(collection,cursor.getLong(0))]=cursor.getString(1)
                    }
                }
                result.toList()
            }
        } catch(e:Exception){error=e.localizedMessage ?: "无法读取接收文件"}
    }
    BackHandler(onBack=back)
    Column(Modifier.fillMaxSize().background(Color(0xff17141e)).systemBarsPadding().padding(20.dp)) {
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            TextButton(onClick=back){Text("返回文件",color=Color(0xffc4f34c))}
            TextButton(onClick={picker.launch(arrayOf("*/*"))}) { Text("添加其他文件",color=Color(0xffc4f34c)) }
        }
        Text("长按文件，拖到桌面圆章发送",color=Color.White,modifier=Modifier.padding(vertical=10.dp))
        if(error.isNotEmpty())Text(error,color=Color.White)
        LazyColumn {
            items(files,key={it.first.toString()}) { (uri,name) ->
                AndroidView(modifier=Modifier.fillMaxWidth().padding(bottom=4.dp),factory={ TextView(it).apply {
                    setTextColor(android.graphics.Color.WHITE);setBackgroundColor(0xff302639.toInt())
                    val pad=(16*resources.displayMetrics.density).toInt();setPadding(pad,pad,pad,pad);textSize=16f
                } },update={ view ->
                    view.text=name
                    view.setOnLongClickListener {
                        val clip=ClipData.newUri(resolver,name,uri)
                        it.startDragAndDrop(clip,View.DragShadowBuilder(it),null,
                            View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ)
                    }
                })
            }
        }
    }
}