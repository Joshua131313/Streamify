package com.streamify.app.data

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.streamify.app.PlayerActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object SportsGameTracking {
    private val keys=MutableStateFlow<Set<String>>(emptySet())
    val tracked=keys.asStateFlow()
    internal fun set(value:Set<String>){keys.value=value}
    fun toggle(context:Context,game:Game) {
        val intent=Intent(context,SportsTrackingService::class.java).setAction(if(game.key in keys.value)"stop" else "track").putExtra("game",game)
        if(game.key in keys.value)context.startService(intent) else context.startForegroundService(intent)
    }
}

class SportsTrackingService:Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    private val games=linkedMapOf<String,Game>()
    private var worker:Job?=null
    private var foregroundKey:String?=null
    private val manager by lazy {getSystemService(NotificationManager::class.java)}
    private fun notificationId(game:Game)=20000+(game.key.hashCode() and 0x3fffffff)
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onCreate(){super.onCreate();manager.createNotificationChannel(NotificationChannel("tracked-games","Tracked games",NotificationManager.IMPORTANCE_LOW))}
    @Suppress("DEPRECATION")
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val game=intent?.getSerializableExtra("game") as? Game?:run {stopSelf();return START_NOT_STICKY}
        if(intent.action=="stop") {games.remove(game.key);manager.cancel(notificationId(game))}
        else {games[game.key]=game;promote(game)}
        SportsGameTracking.set(games.keys.toSet())
        if(games.isEmpty()){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY}
        if(foregroundKey !in games)promote(games.values.first())
        if(worker?.isActive!=true)worker=scope.launch {
            while(isActive&&games.isNotEmpty()) {
                for((key,previous) in games.toMap()) {
                    val fresh=try {SportsData.center(previous).game}catch(error:Exception){ensureActive();previous}
                    if(key !in games)continue
                    if(fresh.state=="post")games.remove(key) else games[key]=fresh
                    manager.notify(notificationId(fresh),notification(fresh))
                }
                if(games.isNotEmpty() && foregroundKey !in games)promote(games.values.first())
                SportsGameTracking.set(games.keys.toSet())
                if(games.isNotEmpty())delay(30_000)
            }
            stopForeground(STOP_FOREGROUND_DETACH);stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun promote(game:Game){startForeground(notificationId(game),notification(game));foregroundKey=game.key}
    private fun notification(game:Game):Notification {
        val id=notificationId(game)
        val open=PendingIntent.getActivity(this,id,PlayerActivity.gameIntent(this,game),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,id,Intent(this,SportsTrackingService::class.java).setAction("stop").putExtra("game",game),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,"tracked-games").setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("${game.away.abbreviation} ${game.away.score.ifBlank {"–"}} · ${game.home.score.ifBlank {"–"}} ${game.home.abbreviation}")
            .setContentText(listOfNotNull(game.status,game.hockeySummary).joinToString(" · "))
            .setContentIntent(open).setOngoing(game.state!="post").setOnlyAlertOnce(true).setShowWhen(false)
            .addAction(Notification.Action.Builder(null,"Watch",open).build())
            .addAction(Notification.Action.Builder(null,"Stop tracking",stop).build())
            .setVisibility(Notification.VISIBILITY_PUBLIC).build()
    }
    override fun onDestroy(){scope.cancel();games.values.forEach {manager.cancel(notificationId(it))};games.clear();SportsGameTracking.set(emptySet());super.onDestroy()}
    override fun onTimeout(startId:Int,fgsType:Int){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()}
}
