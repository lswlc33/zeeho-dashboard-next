package io.github.lswlc33.zeehocoui.data

import io.github.lswlc33.zeehocoui.platform.AppHostRequestIdentity
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppHostRequestTest {
    private val viewer = AppAccount("synthetic_viewer", "synthetic_viewer_token", "900001")
    private val owner = AppAccount("synthetic_owner", "synthetic_owner_token", "900002")
    private fun state() = AppState(accounts = listOf(viewer, owner), currentAccountId = viewer.id,
        vehicles = listOf(AppVehicle("SYNTHETIC_VIN", "Synthetic vehicle", owner.id)),
        selectedVin = "SYNTHETIC_VIN", selectedVehicleAccountId = owner.id,
        accountsLoaded = true, accountEpoch = 7, vehicleEpoch = 11)
    private fun identity() = AppHostRequestIdentity(viewer.id, owner.id, "SYNTHETIC_VIN", 7, 11)

    @Test fun aggregateOwnerDoesNotHaveToBeTheViewingAccount() {
        assertTrue(identity().matches(state()))
    }
    @Test fun sameVinCannotBorrowAnotherOwnerMembership() {
        assertFalse(identity().matches(state().copy(selectedVehicleAccountId = viewer.id)))
    }
    @Test fun eitherGenerationInvalidatesAnInMemoryRequest() {
        assertFalse(identity().matches(state().copy(accountEpoch = 8)))
        assertFalse(identity().matches(state().copy(vehicleEpoch = 12)))
    }
    @Test fun returningToTheSamePrincipalDoesNotReviveAnOldRequest() {
        assertFalse(identity().matches(state().copy(accountEpoch = 9, vehicleEpoch = 13)))
    }
    @Test fun unknownStorageAndChangedSelectionsFailClosed() {
        assertFalse(identity().matches(state().copy(accountsLoaded = false)))
        assertFalse(identity().matches(state().copy(currentAccountId = owner.id)))
        assertFalse(identity().matches(state().copy(selectedVin = "OTHER_SYNTHETIC_VIN")))
    }
}
