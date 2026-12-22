package com.streamify.app.data

import android.app.*
import android.content.Context
import android.content.Intent
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.streamify.app.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.net.URI

internal fun sportsAlertTopic(key:String):String? {
    val parts=key.split(':');if(parts.size!=2||!parts[1].matches(Regex("[A-Za-z0-9]{1,32}")))return null
    val league=League.entries.firstOrNull {it.name.equals(parts[0],true)||it.espnSlug.equals(parts[0],true)}?:return null
    return "streamify_live_${league.espnSlug.replace('-','_')}_${webTeamAbbreviation(league,parts[1]).lowercase()}"
}
data class SportsAlertRoute(val league:League,val event:String)
internal fun parseSportsAlertRoute(value:String?):SportsAlertRoute? {
    val uri=runCatching {URI(value.orEmpty())}.getOrNull()?:return null
    if(uri.scheme!="streamify"||uri.host!="sports"||uri.path!="/watch"||uri.fragment!=null||uri.userInfo!=null||uri.port!=-1)return null
    val values=uri.rawQuery.orEmpty().split('&').map {it.split('=',limit=2)}
    if(values.size!=2||values.any {it.size!=2}||values.map {it[0]}.toSet()!=setOf("league","event"))return null
    val query=values.associate {it[0] to it[1]}
    val league=League.entries.firstOrNull {it.espnSlug==query["league"]}?:return null
    val event=query["event"]?.takeIf {it.matches(Regex("[0-9]{1,32}"))}?:return null
    return SportsAlertRoute(league,event)
}

object SportsLiveAlerts {
    // Enable after notifyFollowedTeamsLive is deployed. The current Firebase
    // project rejects deployment until billing is configured.
    const val configured=false
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutex=Mutex()
    const val channel="live-team-alerts"
    fun channel(context:Context){context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(channel,"Followed teams live",NotificationManager.IMPORTANCE_DEFAULT))}
    fun sync(context:Context,teams:Set<String>,enabled:Boolean) {
        if(!configured)return
        val prefs=context.getSharedPreferences("streamify-notifications",Context.MODE_PRIVATE)
        val desired=if(enabled)teams.mapNotNull(::sportsAlertTopic).toSet() else emptySet()
        prefs.edit().putStringSet("desired",desired).apply()
        val existing=prefs.getStringSet("applied",emptySet()).orEmpty()
        if(desired.isEmpty()&&existing.isEmpty())return
        channel(context)
        scope.launch {mutex.withLock {
            val messaging=FirebaseMessaging.getInstance()
            if(enabled)messaging.isAutoInitEnabled=true
            val applied=prefs.getStringSet("applied",emptySet()).orEmpty().toMutableSet()
            try {
                while(true) {
                    val target=prefs.getStringSet("desired",emptySet()).orEmpty()
                    val remove=(applied-target).firstOrNull()
                    val add=(target-applied).firstOrNull()
                    if(remove!=null){messaging.unsubscribeFromTopic(remove).await();applied.remove(remove)}
                    else if(add!=null){messaging.subscribeToTopic(add).await();applied.add(add)} else break
                    prefs.edit().putStringSet("applied",applied.toSet()).apply()
                }
                if(prefs.getStringSet("desired",emptySet()).isNullOrEmpty())messaging.isAutoInitEnabled=false
            }catch(_:Exception){coroutineContext.ensureActive() /* Retry on the next app/account/follow update. */}
        }}
    }
}

class SportsLiveMessagingService:FirebaseMessagingService() {
    override fun onMessageReceived(message:RemoteMessage) {
        val route=message.data["streamify_route"]?:return
        val parsed=parseSportsAlertRoute(route)?:return
        val manager=getSystemService(NotificationManager::class.java)
        if(!manager.areNotificationsEnabled())return
        SportsLiveAlerts.channel(this)
        val id="${parsed.league}:${parsed.event}".hashCode() and 0x3fffffff
        val open=PendingIntent.getActivity(this,id,Intent(this,MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("streamify_route",route),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(id,Notification.Builder(this,SportsLiveAlerts.channel).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(message.notification?.title?:"Your followed team is live")
            .setContentText(message.notification?.body?:"Tap to watch the game.").setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build())
    }
}
