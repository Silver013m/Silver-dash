package com.silver.dash

import android.Manifest
import android.content.pm.PackageManager
import android.content.ComponentName
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.Handler
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.cos
import kotlin.math.sin

private val Bg=Color(0xFF070B12)
private val Panel=Color(0xFF101925)
private val Cyan=Color(0xFF42D9FF)
private val Silver=Color(0xFFD7E1EA)
private val Muted=Color(0xFF8293A5)
private data class Track(val title:String,val artist:String,val uri:String)

class MainActivity:ComponentActivity(){
 private var player:MediaController?=null
 private var controllerFuture:ListenableFuture<MediaController>?=null
 private lateinit var locationManager:LocationManager
 private var locationListener:LocationListener?=null
 private var speedSink:((Float,Boolean)->Unit)?=null
 private var refreshLibrary:(()->Unit)?=null
 private val mainHandler=Handler(Looper.getMainLooper())
 private var staleGpsTask:Runnable?=null
 private val permissionRequest=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){
  startGps();refreshLibrary?.invoke()
 }
 override fun onCreate(savedInstanceState:Bundle?){
  super.onCreate(savedInstanceState)
  locationManager=getSystemService(LOCATION_SERVICE) as LocationManager
  val sessionToken=SessionToken(this,ComponentName(this,PlaybackService::class.java))
  controllerFuture=MediaController.Builder(this,sessionToken).buildAsync().also{future->
   future.addListener({try{player=future.get()}catch(_:Exception){}},mainExecutor)
  }
  setContent{
   var speed by remember{mutableFloatStateOf(0f)}
   var gpsLive by remember{mutableStateOf(false)}
   var tracks by remember{mutableStateOf(emptyList<Track>())}
   var selected by remember{mutableIntStateOf(-1)}
   var playing by remember{mutableStateOf(false)}
   var message by remember{mutableStateOf("Scanning music…")}
   speedSink={v,live->speed=v;gpsLive=live}
   refreshLibrary={tracks=scanTracks();message=if(tracks.isEmpty()) "No music found. Grant audio permission and add music files." else ""}
   LaunchedEffect(Unit){
    val audio=if(android.os.Build.VERSION.SDK_INT>=33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    val wanted=listOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION,audio)
    val missing=wanted.distinct().filter{ContextCompat.checkSelfPermission(this@MainActivity,it)!=PackageManager.PERMISSION_GRANTED}
    if(missing.isEmpty()){startGps();refreshLibrary?.invoke()}else permissionRequest.launch(missing.toTypedArray())
   }
   DisposableEffect(Unit){onDispose{stopGps();speedSink=null;refreshLibrary=null}}
   MaterialTheme(colorScheme=darkColorScheme(background=Bg,surface=Panel,primary=Cyan,onBackground=Silver,onSurface=Silver)){
    Row(Modifier.fillMaxSize().background(Bg).padding(12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
     Column(Modifier.weight(1f).fillMaxHeight().background(Panel,RoundedCornerShape(22.dp)).padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally){
      Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
       Text("SILVER DASH",color=Silver,fontWeight=FontWeight.Bold,letterSpacing=2.sp)
       Text(if(gpsLive)"GPS • LIVE" else "GPS • WAITING",color=if(gpsLive)Cyan else Muted,fontSize=10.sp)
      }
      Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){AnalogGauge(speed)}
      Text("GPS SPEED / KM/H",color=Muted,fontSize=11.sp,letterSpacing=2.sp)
     }
     Column(Modifier.weight(1f).fillMaxHeight().background(Panel,RoundedCornerShape(22.dp)).padding(12.dp)){
      Text("LOCAL MUSIC",color=Silver,fontWeight=FontWeight.Bold,letterSpacing=2.sp)
      Spacer(Modifier.height(7.dp))
      if(tracks.isEmpty()){Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){Text(message,color=Muted,fontSize=12.sp)}}
      else{LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
       itemsIndexed(tracks){index,track->
        Column(Modifier.fillMaxWidth().background(if(index==selected)Color(0xFF193448)else Color.Transparent,RoundedCornerShape(9.dp))
         .clickable{selected=index;playTrack(track);playing=true}.padding(horizontal=9.dp,vertical=6.dp)){
         Text(track.title,color=Silver,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=13.sp)
         Text(track.artist,color=Muted,maxLines=1,fontSize=10.sp)
        }
       }
      }}
      HorizontalDivider(color=Color(0xFF293847))
      val current=tracks.getOrNull(selected)
      Text(current?.title?:"Choose a track",color=Silver,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=7.dp))
      Text(current?.artist?:"Music stored on this phone",color=Muted,fontSize=10.sp)
      Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically){
       TextButton(onClick={if(tracks.isNotEmpty()){selected=if(selected<=0)tracks.lastIndex else selected-1;playTrack(tracks[selected]);playing=true}}){Text("PREV",color=Cyan)}
       Button(onClick={
        if(player?.isPlaying==true){player?.pause();playing=false}
        else if(selected>=0){player?.play();playing=true}
        else if(tracks.isNotEmpty()){selected=0;playTrack(tracks[0]);playing=true}
       },colors=ButtonDefaults.buttonColors(containerColor=Cyan)){Text(if(playing)"PAUSE" else "PLAY",color=Bg,fontWeight=FontWeight.Bold)}
       TextButton(onClick={if(tracks.isNotEmpty()){selected=if(selected<0)0 else(selected+1)%tracks.size;playTrack(tracks[selected]);playing=true}}){Text("NEXT",color=Cyan)}
      }
     }
    }
   }
  }
 }
 private fun playTrack(t:Track){player?.setMediaItem(MediaItem.fromUri(t.uri));player?.prepare();player?.play()}
 private fun markGpsStale(){
  staleGpsTask?.let{mainHandler.removeCallbacks(it)}
  val task=Runnable{speedSink?.invoke(0f,false)}
  staleGpsTask=task
  mainHandler.postDelayed(task,5000L)
 }
 private fun clearGpsStale(){staleGpsTask?.let{mainHandler.removeCallbacks(it)};staleGpsTask=null}
 private fun startGps(){
  val fine=ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
  val coarse=ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
  if(!fine&&!coarse){clearGpsStale();speedSink?.invoke(0f,false);return}
  stopGps()
  val provider=when{
   fine&&locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)->LocationManager.GPS_PROVIDER
   locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)->LocationManager.NETWORK_PROVIDER
   else->{clearGpsStale();speedSink?.invoke(0f,false);return}
  }
  val callback=object:LocationListener{
   override fun onLocationChanged(location:Location){
    val kmh=if(location.hasSpeed())(location.speed*3.6f).coerceAtLeast(0f)else 0f
    speedSink?.invoke(kmh,true)
    markGpsStale()
   }
  }
  locationListener=callback
  try{locationManager.requestLocationUpdates(provider,500L,0.5f,callback,Looper.getMainLooper())}
  catch(_:SecurityException){clearGpsStale();speedSink?.invoke(0f,false)}
  catch(_:IllegalArgumentException){clearGpsStale();speedSink?.invoke(0f,false)}
 }
 private fun stopGps(){clearGpsStale();locationListener?.let{try{locationManager.removeUpdates(it)}catch(_:SecurityException){}};locationListener=null}
 private fun scanTracks():List<Track>{
  val permission=if(android.os.Build.VERSION.SDK_INT>=33)Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
  if(ContextCompat.checkSelfPermission(this,permission)!=PackageManager.PERMISSION_GRANTED)return emptyList()
  val collection=MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
  val projection=arrayOf(MediaStore.Audio.Media._ID,MediaStore.Audio.Media.TITLE,MediaStore.Audio.Media.ARTIST)
  val result=mutableListOf<Track>()
  contentResolver.query(collection,projection,MediaStore.Audio.Media.IS_MUSIC+" != 0",null,MediaStore.Audio.Media.TITLE+" COLLATE NOCASE ASC")?.use{c->
   val idCol=c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
   val titleCol=c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
   val artistCol=c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
   while(c.moveToNext()){
    val id=c.getLong(idCol);val uri=android.content.ContentUris.withAppendedId(collection,id).toString()
    result+=Track(c.getString(titleCol)?.takeIf{it.isNotBlank()}?:"Unknown title",c.getString(artistCol)?.takeIf{it.isNotBlank()}?:"Unknown artist",uri)
   }
  }
  return result
 }
 override fun onResume(){super.onResume();if(::locationManager.isInitialized)startGps()}
 override fun onPause(){stopGps();super.onPause()}
 override fun onDestroy(){stopGps();speedSink=null;refreshLibrary=null;controllerFuture?.let{MediaController.releaseFuture(it)};player=null;super.onDestroy()}
}

@Composable
private fun AnalogGauge(speed:Float){
 val smoothSpeed by animateFloatAsState(targetValue=speed, animationSpec=tween(durationMillis=350), label="speed")
 Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
  Canvas(Modifier.fillMaxSize()){
   val d=minOf(size.width,size.height)*0.88f
   val topLeft=Offset((size.width-d)/2f,(size.height-d)/2f)
   val arcSize=Size(d,d);val center=Offset(size.width/2f,size.height/2f);val radius=d*0.40f
   drawArc(Cyan.copy(alpha=.13f),135f,270f,false,topLeft,arcSize,style=Stroke(14f,cap=StrokeCap.Round))
   drawArc(Cyan,135f,smoothSpeed.coerceIn(0f,240f)/240f*270f,false,topLeft,arcSize,style=Stroke(14f,cap=StrokeCap.Round))
   for(i in 0..24){
    val a=Math.toRadians(135.0+i*11.25)
    val outer=Offset(center.x+cos(a).toFloat()*radius,center.y+sin(a).toFloat()*radius)
    val innerR=radius-if(i%2==0)17f else 9f
    val inner=Offset(center.x+cos(a).toFloat()*innerR,center.y+sin(a).toFloat()*innerR)
    drawLine(if(i%2==0)Silver else Muted,inner,outer,if(i%2==0)2.5f else 1.3f,StrokeCap.Round)
    if(i%4==0)drawContext.canvas.nativeCanvas.drawText((i*10).toString(),center.x+cos(a).toFloat()*(radius-34f),center.y+sin(a).toFloat()*(radius-34f)+5f,android.graphics.Paint().apply{color=android.graphics.Color.LTGRAY;textSize=20f;textAlign=android.graphics.Paint.Align.CENTER;isAntiAlias=true})
   }
   val needle=Math.toRadians(135.0+smoothSpeed.coerceIn(0f,240f)/240.0*270.0)
   val end=Offset(center.x+cos(needle).toFloat()*radius*.78f,center.y+sin(needle).toFloat()*radius*.78f)
   drawLine(Color(0xFFFF5964),center,end,4.5f,StrokeCap.Round);drawCircle(Silver,8f,center)
  }
  Column(horizontalAlignment=Alignment.CenterHorizontally){
   Spacer(Modifier.height(32.dp))
   Text(smoothSpeed.toInt().toString().padStart(3,'0'),color=Silver,fontSize=40.sp,fontWeight=FontWeight.Light)
   Text("KM/H",color=Cyan,fontSize=11.sp,letterSpacing=3.sp)
  }
 }
}
