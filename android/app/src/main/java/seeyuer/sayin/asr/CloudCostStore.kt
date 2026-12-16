package seeyuer.sayin.asr

import android.content.Context
import android.util.Log
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

@Entity(tableName = "cloud_cost", indices = [Index(value = ["provider", "startedAt"])])
internal data class CloudCostEntry(
    @PrimaryKey val id: String,
    val provider: String,
    val startedAt: Long,
    val probe: Boolean,
    val completed: Boolean,
    val sentSamples: Long,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val estimateMicros: Long?,
    val priceCheckedOn: String,
)

internal data class CloudCostTotals(val calls: Long, val sentSamples: Long, val micros: Long, val unknown: Long)
internal data class ActiveCloudCost(val provider: CloudProvider, val progress: CloudBillingProgress)

@Dao
internal interface CloudCostDao {
    @Insert suspend fun insert(entry: CloudCostEntry)

    @Query("""
        SELECT COUNT(*) AS calls, COALESCE(SUM(sentSamples),0) AS sentSamples,
            COALESCE(SUM(estimateMicros),0) AS micros, COUNT(*) - COUNT(estimateMicros) AS unknown
        FROM cloud_cost WHERE provider = :provider
    """)
    fun totals(provider: String): Flow<CloudCostTotals>

    @Query("SELECT * FROM cloud_cost WHERE provider = :provider ORDER BY startedAt DESC, id DESC LIMIT 5")
    fun recent(provider: String): Flow<List<CloudCostEntry>>
}

@Database(entities = [CloudCostEntry::class], version = 1, exportSchema = false)
internal abstract class CloudCostDatabase : RoomDatabase() {
    abstract fun costs(): CloudCostDao
}

internal class CloudCostStore(context: Context, name: String = "cloud-cost.db") {
    private val db = Room.databaseBuilder(context.applicationContext, CloudCostDatabase::class.java, name).build()
    private val dao = db.costs()
    private val live = MutableStateFlow<Map<String, ActiveCloudCost>>(emptyMap())
    val active = live.asStateFlow()
    private val writeIssues = MutableStateFlow<Set<CloudProvider>>(emptySet())
    val issues = writeIssues.asStateFlow()

    fun totals(provider: CloudProvider) = dao.totals(provider.name)
    fun recent(provider: CloudProvider) = dao.recent(provider.name)
    fun close() = db.close()

    suspend fun track(
        provider: CloudProvider,
        probe: Boolean,
        stream: suspend ((CloudBillingProgress) -> Unit) -> CloudRecognitionResult,
    ): CloudRecognitionResult {
        val id = UUID.randomUUID().toString()
        val startedAt = System.currentTimeMillis()
        var latest = CloudBillingProgress()
        var completed = false
        return try {
            stream { progress ->
                latest = progress
                live.update { it + (id to ActiveCloudCost(provider, progress)) }
            }.also { completed = true }
        } finally {
            val progress = latest
            try {
                if (progress.sentSamples > 0 || progress.usage != null) withContext(NonCancellable) {
                    val price = CloudPrice.forProvider(provider)
                    val cost = if (completed) price.estimate(progress) else null
                    try {
                        dao.insert(CloudCostEntry(id, provider.name, startedAt, probe, completed, progress.sentSamples,
                            progress.usage?.inputTokens, progress.usage?.outputTokens, cost, price.checkedOn))
                    } catch (_: Exception) {
                        writeIssues.update { it + provider }
                        Log.w("SayInAsr", "Could not save local cloud usage for ${provider.name}")
                    }
                }
            } finally {
                live.update { it - id }
            }
        }
    }
}
