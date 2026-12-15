package panko.app.data

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyTemperatureMeasurementLocation
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Pressure
import androidx.health.connect.client.units.Temperature
import panko.core.ManualReading
import panko.core.SleepScorer
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Writes [HealthExport]'s items to Android Health Connect, where other apps (Google Fit, Fitbit, a doctor's app …) can
 * read them. Write only: Panko never reads anything back. Each record carries a client id and the time it was written
 * as its version, so writing the same minute again replaces the earlier copy.
 */
object HealthConnectSync {
    val PERMISSIONS: Set<String> = setOf(
        HealthPermission.getWritePermission(HeartRateRecord::class),
        HealthPermission.getWritePermission(RestingHeartRateRecord::class),
        HealthPermission.getWritePermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getWritePermission(SleepSessionRecord::class),
        HealthPermission.getWritePermission(OxygenSaturationRecord::class),
        HealthPermission.getWritePermission(RespiratoryRateRecord::class),
        HealthPermission.getWritePermission(StepsRecord::class),
        HealthPermission.getWritePermission(BodyTemperatureRecord::class),
        HealthPermission.getWritePermission(BloodPressureRecord::class),
        HealthPermission.getWritePermission(WeightRecord::class),
    )

    /** For the settings switch: hands Android's own permission screen what Panko asks for. */
    fun permissionContract() = PermissionController.createRequestPermissionResultContract()

    enum class Availability { READY, NOT_INSTALLED, NEEDS_UPDATE }

    fun availability(ctx: Context): Availability = when (HealthConnectClient.getSdkStatus(ctx)) {
        HealthConnectClient.SDK_AVAILABLE -> Availability.READY
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> Availability.NEEDS_UPDATE
        else -> Availability.NOT_INSTALLED
    }

    suspend fun granted(ctx: Context): Set<String> =
        if (availability(ctx) != Availability.READY) emptySet()
        else HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions().intersect(PERMISSIONS)

    /**
     * Writes everything from where the last export left off (see [HealthExport.from]) up to the store's complete
     * history. Returns a line for the event log; [Prefs.healthConnectUntilUtc] moves only when the write succeeded.
     */
    suspend fun run(ctx: Context, db: Db, prefs: Prefs, nowUtc: Long = System.currentTimeMillis() / 1000): String {
        if (availability(ctx) != Availability.READY) return "Health Connect: not available on this phone"
        val client = HealthConnectClient.getOrCreate(ctx)
        val granted = client.permissionController.getGrantedPermissions()
        val zone = ZoneId.systemDefault()
        val to = minOf(db.historyCompleteUtc, nowUtc)
        val from = HealthExport.from(prefs.healthConnectUntilUtc, nowUtc)
        if (to <= from) return "Health Connect: nothing new"
        val insights = Insights(db, zone, prefs.settings(), nowUtc)
        val items = HealthExport.items(db, insights, zone, from, to)
        val records = items.mapNotNull { record(it, zone, nowUtc) }.filter { HealthPermission.getWritePermission(it::class) in granted }
        if (records.isEmpty()) return "Health Connect: nothing to write" + if (granted.isEmpty()) " (no permission)" else ""
        for (chunk in records.chunked(CHUNK)) client.insertRecords(chunk)
        prefs.healthConnectUntilUtc = to
        val byType = records.groupingBy { it::class.simpleName!!.removeSuffix("Record") }.eachCount()
        return "Health Connect: wrote " + byType.entries.joinToString { "${it.value} ${it.key}" }
    }

    private const val CHUNK = 500

    /**
     * Writes readings you just typed in, straight away (the next sync's export would only reach them once the ring's
     * history catches up). Quiet when Health Connect is missing; returns what to tell you when it hasn't allowed the kind.
     */
    suspend fun writeManual(ctx: Context, readings: List<ManualReading>, nowUtc: Long = System.currentTimeMillis() / 1000): String? {
        if (availability(ctx) != Availability.READY) return null
        val client = HealthConnectClient.getOrCreate(ctx)
        val granted = client.permissionController.getGrantedPermissions()
        val zone = ZoneId.systemDefault()
        val all = readings.mapNotNull { record(HealthExport.Manual(it), zone, nowUtc) }
        val records = all.filter { HealthPermission.getWritePermission(it::class) in granted }
        // allowed before this kind existed in Panko: Android asks again when the switch is turned off and on
        if (records.size < all.size) return "Health Connect hasn't allowed this kind yet: turn Health Connect off and on in Settings to allow it"
        client.insertRecords(records)
        return null
    }

    /** Removes a typed-in reading you deleted in Panko from Health Connect too. */
    suspend fun deleteManual(ctx: Context, r: ManualReading) {
        if (availability(ctx) != Availability.READY) return
        val type = manualType(r.kind)
        val client = HealthConnectClient.getOrCreate(ctx)
        if (HealthPermission.getWritePermission(type) !in client.permissionController.getGrantedPermissions()) return
        client.deleteRecords(type, emptyList(), listOf(HealthExport.key(r.id)))
    }

    private fun manualType(k: ManualReading.Kind): kotlin.reflect.KClass<out Record> = when (k) {
        ManualReading.Kind.TEMPERATURE -> BodyTemperatureRecord::class
        ManualReading.Kind.HEART_RATE -> HeartRateRecord::class
        ManualReading.Kind.SPO2 -> OxygenSaturationRecord::class
        ManualReading.Kind.BLOOD_PRESSURE -> BloodPressureRecord::class
        ManualReading.Kind.WEIGHT -> WeightRecord::class
    }

    /** Entered by hand, on whatever device you used: no ring as the device. */
    private fun manualMeta(key: String, version: Long) = Metadata(
        clientRecordId = key, clientRecordVersion = version, recordingMethod = Metadata.RECORDING_METHOD_MANUAL_ENTRY)

    private fun manual(r: ManualReading, zone: ZoneId, version: Long): Record {
        val t = at(r.utc); val off = offset(zone, r.utc); val meta = manualMeta(HealthExport.key(r.id), version)
        return when (r.kind) {
            ManualReading.Kind.TEMPERATURE -> BodyTemperatureRecord(time = t, zoneOffset = off, metadata = meta,
                temperature = Temperature.celsius(r.value), measurementLocation = when (r.site) {
                    ManualReading.Site.EAR -> BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_EAR
                    ManualReading.Site.FOREHEAD -> BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_FOREHEAD
                    ManualReading.Site.MOUTH -> BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_MOUTH
                    ManualReading.Site.ARMPIT -> BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_ARMPIT
                    null -> BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_UNKNOWN
                })
            // a series of one: Health Connect keeps heart rate as series with an end after the start
            ManualReading.Kind.HEART_RATE -> HeartRateRecord(t, off, at(r.utc + 1), off,
                listOf(HeartRateRecord.Sample(t, r.value.toLong())), meta)
            ManualReading.Kind.SPO2 -> OxygenSaturationRecord(t, off, Percentage(r.value), meta)
            ManualReading.Kind.BLOOD_PRESSURE -> BloodPressureRecord(time = t, zoneOffset = off, metadata = meta,
                systolic = Pressure.millimetersOfMercury(r.value), diastolic = Pressure.millimetersOfMercury(r.value2 ?: 0.0),
                bodyPosition = when (r.posture) {
                    ManualReading.Posture.LYING -> BloodPressureRecord.BODY_POSITION_LYING_DOWN
                    ManualReading.Posture.SITTING -> BloodPressureRecord.BODY_POSITION_SITTING_DOWN
                    ManualReading.Posture.STANDING, ManualReading.Posture.MOVING -> BloodPressureRecord.BODY_POSITION_STANDING_UP
                    null -> BloodPressureRecord.BODY_POSITION_UNKNOWN
                }, measurementLocation = BloodPressureRecord.MEASUREMENT_LOCATION_UNKNOWN)
            ManualReading.Kind.WEIGHT -> WeightRecord(time = t, zoneOffset = off, weight = Mass.kilograms(r.value), metadata = meta)
        }
    }

    private val ring = Device(type = Device.TYPE_RING, manufacturer = "Anko", model = "Panko Ring")

    private fun meta(key: String, version: Long) = Metadata(
        clientRecordId = key, clientRecordVersion = version, device = ring, recordingMethod = Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED)
    private fun offset(zone: ZoneId, t: Long): ZoneOffset = zone.rules.getOffset(Instant.ofEpochSecond(t))
    private fun at(t: Long) = Instant.ofEpochSecond(t)

    private fun record(item: HealthExport.Item, zone: ZoneId, version: Long): Record? = when (item) {
        is HealthExport.Manual -> manual(item.reading, zone, version)
        is HealthExport.HeartRate -> {
            val end = item.samples.maxOf { it.first } + 60
            HeartRateRecord(at(item.hourStartUtc), offset(zone, item.hourStartUtc), at(end), offset(zone, end),
                item.samples.map { HeartRateRecord.Sample(at(it.first), it.second.toLong()) }, meta(item.key, version))
        }
        is HealthExport.RestingHeartRate ->
            RestingHeartRateRecord(at(item.utc), offset(zone, item.utc), item.bpm.toLong(), meta(item.key, version))
        is HealthExport.Hrv ->
            HeartRateVariabilityRmssdRecord(at(item.utc), offset(zone, item.utc), item.rmssdMs, meta(item.key, version))
        is HealthExport.Breathing ->
            RespiratoryRateRecord(at(item.utc), offset(zone, item.utc), item.perMinute, meta(item.key, version))
        is HealthExport.Oxygen ->
            OxygenSaturationRecord(at(item.utc), offset(zone, item.utc), Percentage(item.percent.toDouble()), meta(item.key, version))
        is HealthExport.Steps ->
            StepsRecord(at(item.startUtc), offset(zone, item.startUtc), at(item.endUtc), offset(zone, item.endUtc), item.count.toLong(), meta(item.key, version))
        is HealthExport.Sleep -> SleepSessionRecord(
            startTime = at(item.startUtc), startZoneOffset = offset(zone, item.startUtc),
            endTime = at(item.endUtc), endZoneOffset = offset(zone, item.endUtc),
            metadata = meta(item.key, version),
            title = "Panko Ring",
            notes = "Stages estimated by Panko from time of night and heart rate",
            stages = item.stages.map { (a, b, s) -> SleepSessionRecord.Stage(at(a), at(b), stage(s)) },
        )
    }

    private fun stage(s: Int) = when (s) {
        SleepScorer.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
        SleepScorer.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
        SleepScorer.REM -> SleepSessionRecord.STAGE_TYPE_REM
        else -> SleepSessionRecord.STAGE_TYPE_LIGHT
    }
}
