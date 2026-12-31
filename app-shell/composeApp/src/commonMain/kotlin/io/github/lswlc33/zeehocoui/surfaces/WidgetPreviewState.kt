package io.github.lswlc33.zeehocoui.surfaces

/** Keeps the last rendered snapshot while a refresh is loading, canceled, or fails. */
internal data class WidgetPreviewSnapshot<T>(val widgetId: Int, val size: String, val value: T)

internal data class WidgetPreviewState<T>(
    val snapshot: WidgetPreviewSnapshot<T>? = null,
    val requestedWidgetId: Int? = null,
    val requestedSize: String? = null,
    val loading: Boolean = false,
) {
    fun beginRead(widgetId: Int, size: String): WidgetPreviewState<T> =
        copy(requestedWidgetId = widgetId, requestedSize = size, loading = true)

    fun acceptRead(widgetId: Int, size: String, value: T): WidgetPreviewState<T> =
        if (matchesRequest(widgetId, size)) copy(snapshot = WidgetPreviewSnapshot(widgetId, size, value), loading = false) else this

    fun finishRead(widgetId: Int, size: String): WidgetPreviewState<T> =
        if (matchesRequest(widgetId, size)) copy(loading = false) else this

    fun snapshotFor(widgetId: Int, size: String): T? =
        snapshot?.takeIf { it.widgetId == widgetId && it.size == size }?.value

    fun loadingFor(widgetId: Int, size: String): Boolean =
        loading && requestedWidgetId == widgetId && requestedSize == size

    private fun matchesRequest(widgetId: Int, size: String): Boolean =
        requestedWidgetId == widgetId && requestedSize == size
}
