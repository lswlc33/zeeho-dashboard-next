package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File

internal fun modelRepoContracts(context: Context) {
    val origin = "https://official.example.org/fixture.gltf"
    val item = CouiVehicleRepo.Item("synthetic", "Synthetic", "fixture.gltf", 0, origin)
    check(CouiVehicleRepo.candidates(item, true).first() == origin) { "official CDN must precede repository mirrors" }
    val candidates = CouiVehicleRepo.candidates(item, true)
    fun reset() { CouiVehicleAssetCache.files.clear(); CouiVehicleAssetCache.calls.clear(); CouiVehicleAssetCache.before = null }
    reset()
    // A plausible glTF header is not a successful complete model.
    CouiVehicleAssetCache.files[origin] = File(context.filesDir, "truncated.gltf").apply { writeText("{\"asset\":{\"version\":\"2.0\"},") }
    val valid = File(context.filesDir, "repo-good.gltf").apply { writeText("""{"asset":{"version":"2.0"}}""") }
    CouiVehicleAssetCache.files[candidates[1]] = valid
    check(CouiVehicleRepo.prepare(context, item, true) == candidates[1]) { "complete validation failure must fall through to a mirror" }
    check(CouiVehicleAssetCache.calls.map { it.first } == candidates.take(2))
    reset()
    CouiVehicleAssetCache.files[origin] = valid
    check(CouiVehicleRepo.prepare(context, item, true) == origin)
    check(CouiVehicleAssetCache.calls.size == 1) { "validated official source must not touch mirrors" }
    reset()
    CouiVehicleAssetCache.files[origin] = File(context.filesDir, "missing-resource.gltf").apply { writeText("""{"asset":{"version":"2.0"},"buffers":[{"uri":"missing.bin"}]}""") }
    CouiVehicleAssetCache.files[candidates[1]] = valid
    check(CouiVehicleRepo.prepare(context, item, true) == candidates[1]) { "missing external resources must fail the candidate" }
    reset()
    CouiVehicleAssetCache.before = { Thread.sleep(25) }
    check(CouiVehicleRepo.prepare(context, item, true, totalTimeoutMillis = 10) == "")
    check(CouiVehicleAssetCache.calls.size == 1) { "expired total budget must not start another candidate" }
    reset()
    check(CouiVehicleRepo.prepare(context, item, true, isCurrent = { false }) == "")
    check(CouiVehicleAssetCache.calls.isEmpty())
    println("Repository official-first complete validation, missing-resource fallback, total deadline and stale-owner guard: OK")
}
