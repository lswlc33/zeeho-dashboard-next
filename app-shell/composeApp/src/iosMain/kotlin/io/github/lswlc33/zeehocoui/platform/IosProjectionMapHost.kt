@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import io.github.suqi8.coui.kmp.theme.COUITheme
import platform.CoreLocation.CLLocationCoordinate2DMake
import platform.MapKit.MKCoordinateRegionMakeWithDistance
import platform.MapKit.MKMapView
import platform.MapKit.MKMapTypeStandard
import platform.UIKit.UIUserInterfaceStyle

/** MapKit-backed projection surface used by the iOS navigation workspace. */
public class IosProjectionMapHost : ProjectionMapHost {
    override val available: Boolean = true

    @Composable
    override fun Preview(modifier: Modifier) {
        val dark = COUITheme.colorScheme.isDark
        UIKitView(
            modifier = modifier,
            factory = { createMapView(dark, interactive = false) },
            update = { mapView -> updateMapView(mapView, dark, interactive = false) },
        )
    }

    @Composable
    override fun LandscapeViewer(modifier: Modifier) {
        val dark = COUITheme.colorScheme.isDark
        UIKitView(
            modifier = modifier,
            factory = { createMapView(dark, interactive = true) },
            update = { mapView -> updateMapView(mapView, dark, interactive = true) },
        )
    }

    private fun createMapView(dark: Boolean, interactive: Boolean): MKMapView =
        MKMapView().apply { updateMapView(this, dark, interactive) }

    private fun updateMapView(mapView: MKMapView, dark: Boolean, interactive: Boolean) {
        mapView.mapType = MKMapTypeStandard
        mapView.overrideUserInterfaceStyle = if (dark) UIUserInterfaceStyle.UIUserInterfaceStyleDark else UIUserInterfaceStyle.UIUserInterfaceStyleLight
        mapView.showsCompass = interactive
        mapView.showsScale = interactive
        mapView.showsUserLocation = false
        mapView.isScrollEnabled = interactive
        mapView.isZoomEnabled = interactive
        mapView.isRotateEnabled = interactive
        mapView.isPitchEnabled = interactive
        if (mapView.region.span.latitudeDelta == 0.0 && mapView.region.span.longitudeDelta == 0.0) {
            // Synthetic fallback center only; no user location is persisted or inferred.
            mapView.setRegion(
                MKCoordinateRegionMakeWithDistance(CLLocationCoordinate2DMake(31.2304, 121.4737), 1800.0, 1800.0),
                animated = false,
            )
        }
    }
}
