package io.github.lswlc33.zeehowebnext

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import org.json.JSONObject

/** 真机 Android/Compose 生命周期验证，连接状态为合成值，不涉及真实 BLE 或车辆。 */
class CouiGaugeLifecycleInstrumentation : Instrumentation() {
    private var assertions = 0
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    private fun verify(condition: Boolean, description: String) {
        assertions++
        check(condition) { description }
    }
    private fun settle() {
        waitForIdleSync()
        SystemClock.sleep(120)
        waitForIdleSync()
    }
    private fun checkedOnMain(block: () -> Unit) {
        var failure: Throwable? = null
        runOnMainSync { try { block() } catch (caught: Throwable) { failure = caught } }
        failure?.let { throw it }
    }
    override fun onStart() {
        var activity: CouiGaugeLifecycleProbeActivity? = null
        try {
            check(targetContext.packageName == "io.github.lswlc33.zeehocoui.gaugeprobe")
            activity = startActivitySync(Intent(targetContext, CouiGaugeLifecycleProbeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as CouiGaugeLifecycleProbeActivity
            val page = requireNotNull(activity)
            settle()
            checkedOnMain {
                verify(page.connected && page.retirements == 0 && page.foreground == listOf(true), "初始前台不退役会话：connected=${page.connected}, retirements=${page.retirements}, states=${page.foreground}")
                page.revision.value = 1
            }
            settle()
            lateinit var oldOwner: CouiGaugeLifecycleProbeActivity.ProbeOwner
            checkedOnMain {
                verify(page.connected && page.retirements == 0, "普通重组保留连接")
                oldOwner = page.owner.value
                page.owner.value = CouiGaugeLifecycleProbeActivity.ProbeOwner()
            }
            settle()
            checkedOnMain {
                verify(page.connected && page.retirements == 0 && page.foreground == listOf(true, true), "前台 owner 换绑不拆链")
                verify(page.callbackRevision == 1, "换绑使用最新界面回调")
                val before = page.foreground.size
                oldOwner.lifecycle.currentState = Lifecycle.State.STARTED
                verify(page.foreground.size == before && page.connected, "旧 owner 暂停回调已移除")
                page.owner.value.lifecycle.currentState = Lifecycle.State.STARTED
                verify(!page.connected && !page.foreground.last(), "当前 owner 暂停立即关闭合成连接")
                page.owner.value.lifecycle.currentState = Lifecycle.State.RESUMED
                verify(page.foreground.last(), "回前台重新同步状态")
                page.connected = true
                page.identity.value = 2L
            }
            settle()
            checkedOnMain {
                verify(page.retirements == 1 && !page.connected, "身份变更只退役一次")
                page.connected = true
                page.mounted.value = false
            }
            settle()
            checkedOnMain {
                verify(page.retirements == 2 && !page.connected, "页面卸载退役连接")
                val before = page.foreground.size
                page.owner.value.lifecycle.currentState = Lifecycle.State.STARTED
                verify(page.foreground.size == before, "卸载后无残留观察器")
            }
            // 环境脉冲每秒一次，连续样本更频繁；时钟必须随每次样本重组推进。
            val clockStart = System.currentTimeMillis()
            for (frame in 0 until 24) {
                var sampledAt = 0L
                checkedOnMain {
                    sampledAt = System.currentTimeMillis()
                    page.clockPulse.value = ((sampledAt - clockStart) / 1000L).toInt()
                    page.clockProjection.value = JSONObject().put("state","ready").put("connected",true)
                        .put("authenticated",true).put("authorizationFresh",true).put("dashRunning",true)
                        .put("dashSeen",true).put("telemetryRunning",true)
                        .put("telemetry",JSONObject().put("speedKph",12.5).put("socPercent",76).put("modeRaw",15))
                        .put("telemetryTimes",JSONObject().put("speedKph",sampledAt).put("socPercent",sampledAt).put("modeRaw",sampledAt))
                }
                settle()
                checkedOnMain {
                    val result = requireNotNull(page.clockResult)
                    verify(result.renderedAt >= sampledAt && result.speed == 12.5 && result.soc == 76.0 && result.mode == 15.0,
                        "第 $frame 帧在秒级脉冲之间保持新样本可见")
                    verify(result.status == "live", "第 $frame 帧不能因旧显示时间误报过期")
                }
            }
            var previousPolls = 0
            checkedOnMain {
                verify(page.pollCount > 0, "可见页面已执行周期观察")
                previousPolls = page.pollCount
                page.pollingOwner.lifecycle.currentState = Lifecycle.State.CREATED
            }
            // 不触发任何 Compose state 更新，验证 ON_STOP 本身会取消计时器。
            SystemClock.sleep(1_200)
            checkedOnMain {
                verify(page.pollCount == previousPolls, "后台无重组机会也不继续轮询")
                page.pollingOwner.lifecycle.currentState = Lifecycle.State.STARTED
            }
            settle()
            checkedOnMain {
                verify(page.pollCount == previousPolls + 1, "回到可见状态立即补读一次")
                previousPolls = page.pollCount
                page.pollingOwner.lifecycle.currentState = Lifecycle.State.RESUMED
            }
            settle()
            checkedOnMain {
                verify(page.pollCount == previousPolls, "STARTED 到 RESUMED 不重复建立轮询")
                page.pollMount.value = false
            }
            settle()
            checkedOnMain { previousPolls = page.pollCount }
            SystemClock.sleep(1_200)
            checkedOnMain { verify(page.pollCount == previousPolls, "卸载周期观察完整取消定时器") }
            finish(0, Bundle().apply { putString("stream", "PASS：$assertions 项真机 Android/Compose 生命周期、连续数据与周期观察检查；连接及数值为合成值，未验真实 BLE/车辆。\n") })
        } catch (failure: Throwable) {
            finish(1, Bundle().apply { putString("stream", "FAIL：" + failure.stackTraceToString()) })
        } finally {
            activity?.let { page -> checkedOnMain { page.finish() } }
        }
    }
}
