package com.streamify.app.downloads

import android.app.*
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import com.streamify.app.data.LocalStore
import com.streamify.app.data.MediaType
import com.streamify.app.data.StreamifyRepository
import kotlinx.coroutines.*
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var worker: Job? = null
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var current: String? = null
    private val store by lazy { DownloadStore.get(this) }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("downloads","Downloads",NotificationManager.IMPORTANCE_LOW))
        startForeground(700, notification("Preparing downloads"))
    }
    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this,0,Intent(this,DownloadsActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,"downloads").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Streamify downloads")
            .setContentText(text).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val key = intent?.getStringExtra("key").orEmpty()
        when(intent?.action) {
            "pause" -> {
                store.change(key) { it.afterProgressCommand("pause") }
                if (current == key && store.get(key)?.state == "paused") connection?.disconnect()
            }
            "resume" -> store.change(key) { it.afterProgressCommand("resume") }
            "delete" -> {val keys=intent?.getStringArrayListExtra("keys")?.toSet() ?: setOf(key);store.markDeleting(keys);if(current in keys) connection?.disconnect()}
        }
        if(worker?.isActive != true) worker = scope.launch {
            while(isActive) {
                val deleting = store.items.value.filter { it.state == "deleting" }
                store.removeAll(deleting.map { it.key }.toSet())
                if (deleting.any { it.cinejoyStatusURL.isNotBlank() }) withContext(Dispatchers.IO) {
                    deleting.map { it.cinejoyStatusURL }.distinct().forEach(CinejoyDownloads::release)
                }
                val next = store.claimQueued() ?: break
                current=next.key
                withContext(Dispatchers.IO) {
                    val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Streamify:download")
                    lock.acquire(60 * 60 * 1000L)
                    try { transfer(next) }
                    catch (e: Exception) {
                        val online = com.streamify.app.data.NetworkStatus.get(this@DownloadService).online.value
                        store.change(next.key) { if(it.state in listOf("resolving","downloading")) it.copy(state=if(online) "error" else "paused",error=if(online) e.localizedMessage ?: "Download interrupted. Tap retry." else "",bytes=store.file(it.key).length()) else it }
                    } finally { connection?.disconnect();connection=null;if(lock.isHeld) lock.release() }
                }
                current=null
            }
            stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun active(key: String) = store.get(key)?.state in listOf("resolving","downloading")
    private suspend fun transfer(initial: DownloadItem) {
        val key = initial.key
        if (!active(key)) return
        var item = store.get(key) ?: return
        val file = store.file(key)
        if(item.total>0 && file.length()==item.total) {
            store.change(key) { if (active(key)) it.copy(state="complete",bytes=item.total) else it }
            return
        }
        fun saveCaption(url:String?) {
            if(url==null || !active(key) || store.subtitleFile(key).exists()) return
            runCatching {SubtitleDownload.save(store,key,SubtitleDownload.fetch(url)) {active(key)}}
        }
        suspend fun resolveIdentity(): DownloadItem {
            if (item.mediaType != MediaType.ANIME || item.animeTarget != null) return item
            val target = StreamifyRepository(LocalStore(applicationContext)).animeDownload(item.id, item.season, item.episode)
                ?: error("No verified download source matches this anime episode.")
            if (!active(key)) throw CancellationException("Download paused or removed")
            item = item.copy(animeTarget = target)
            store.change(key) { if (active(key)) it.copy(animeTarget = target) else it }
            return item
        }
        val cinejoy = item.cinejoyOption.isNotBlank()
        suspend fun resolveLink(): String {
            if (!cinejoy) return DownloadResolver.resolve(resolveIdentity(), ::saveCaption)
            return CinejoyDownloads.resolve(store.get(key) ?: item, active = { active(key) }, update = { preparation ->
                store.change(key) {
                    it.copy(cinejoyStatusURL = preparation.statusURL, cinejoyPhase = preparation.phase, cinejoyFraction = preparation.fraction)
                }
                store.get(key)?.takeIf { it.state == "resolving" }?.cinejoyProgressLabel()?.let { label ->
                    getSystemService(NotificationManager::class.java).notify(700, notification("${item.title} · $label"))
                }
            })
        }
        var link = if (item.url.isBlank()) resolveLink() else item.url
        if(!cinejoy && item.url.isNotBlank() && !store.subtitleFile(key).exists() && active(key)) {
            try { saveCaption(DownloadResolver.subtitle(resolveIdentity())) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { /* A missing subtitle does not block an existing video transfer. */ }
        }
        if(!active(key)) return
        fun connect(url: String): HttpURLConnection {
            val address = URL(url)
            if (cinejoy) check(CinejoyDownloads.allowedTransferURL(address)) { "Unsupported Cinejoy video address." }
            val c = address.openConnection() as HttpURLConnection
            if (cinejoy) c.instanceFollowRedirects = false
            connection=c; c.connectTimeout=15000;c.readTimeout=20000
            c.setRequestProperty("Accept-Encoding","identity")
            if(file.length()>0) { c.setRequestProperty("Range","bytes=${file.length()}-"); if(item.validator.isNotBlank()) c.setRequestProperty("If-Range",item.validator) }
            return c
        }
        var c = connect(link)
        if(c.responseCode in listOf(401,403,404,410)) {
            c.disconnect();link=resolveLink()
            check(file.length()==0L || link==item.url || item.validator.isNotBlank()) { "Source changed. Delete this partial download and download again." }
            c=connect(link)
        }
        if(!active(key)) return
        check(if (cinejoy) CinejoyDownloads.allowedTransferURL(c.url) else c.url.protocol=="https") { "Unsupported download redirect." }
        val offset=file.length()
        val validator = c.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") } ?: c.getHeaderField("Last-Modified").orEmpty()
        val type=c.contentType.orEmpty().substringBefore(';')
        check(type.startsWith("video/") || type=="application/octet-stream") { "Source did not return video. Try again later." }
        if(offset>0) {
            check(DownloadRange.valid(c.responseCode,c.getHeaderField("Content-Range"),offset,item.total)) { "Source cannot safely resume. Delete the partial download and try again." }
            check(item.validator.isBlank() || validator==item.validator) { "The video changed. Delete the partial download and try again." }
        } else check(c.responseCode==200) { "Download failed (${c.responseCode})." }
        val total=if(offset>0) item.total else c.contentLengthLong
        check(total>0) { "Source did not provide a download size." }
        check(store.directory.usableSpace > total-offset+32_000_000) { "Not enough free space for this download." }
        store.change(key) { if(active(key)) it.copy(url=link,validator=validator,total=total,bytes=offset,state="downloading") else it }
        c.inputStream.use { input -> RandomAccessFile(file,"rw").use { output ->
            output.seek(offset)
            val buffer=ByteArray(65536)
            var count=offset;var last=0L
            while(count<total && store.get(key)?.state=="downloading") {
                val n=input.read(buffer,0,minOf(buffer.size.toLong(),total-count).toInt())
                if (!active(key)) break
                check(n>0) { "Connection ended early. Tap retry to resume." }
                output.write(buffer,0,n);count+=n
                if(System.currentTimeMillis()-last>1000) {
                    last=System.currentTimeMillis()
                    store.change(key) { it.copy(bytes=count) }
                    getSystemService(NotificationManager::class.java).notify(700,notification("${item.title} · ${count*100/total}%"))
                }
            }
            output.fd.sync()
            store.change(key) { it.copy(bytes=count,state=if(count==total && it.state=="downloading") "complete" else it.state) }
        } }
    }
    override fun onTimeout(startId: Int, fgsType: Int) { pauseAll();stopSelf() }
    private fun pauseAll() {
        store.items.value.filter { it.state in listOf("resolving","downloading","queued") }.forEach { store.change(it.key) { value -> value.copy(state="paused",bytes=store.file(value.key).length()) } }
        connection?.disconnect()
    }
    override fun onDestroy() { pauseAll();scope.cancel();super.onDestroy() }
}
