package com.tony.lightvw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.tony.lightvw.data.GarageVehicle
import com.tony.lightvw.data.LockState
import com.tony.lightvw.data.VehicleSnapshot
import com.tony.lightvw.data.VwCommand
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightFullscreenModal
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTextField
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, HomeScreenViewModel>(sealedActivity) {

    override val viewModelClass: Class<HomeScreenViewModel>
        get() = HomeScreenViewModel::class.java

    override fun createViewModel(): HomeScreenViewModel =
        HomeScreenViewModel(lightContext.dataStore)

    @Composable
    override fun Content() {
        val state by viewModel.state.collectAsState()
        val themeColors by LightThemeController.colors.collectAsState()

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                when (state.screen) {
                    Screen.Setup -> SetupContent(
                        state = state,
                        onEditEmail = {
                            editText(
                                title = "VW account email",
                                text = state.email,
                                singleLine = true,
                                autoCapitalize = false,
                                submitLabel = "NEXT",
                            ) { result ->
                                if (result is LightTextEditResult.Submitted) viewModel.setEmail(result.text)
                            }
                        },
                        onEditPassword = {
                            editText(
                                title = "VW password",
                                text = state.password,
                                singleLine = true,
                                autoCapitalize = false,
                                password = true,
                                submitLabel = "NEXT",
                            ) { result ->
                                if (result is LightTextEditResult.Submitted) viewModel.setPassword(result.text)
                            }
                        },
                        onEditSpin = {
                            editText(
                                title = "4-digit S-PIN",
                                text = state.spin,
                                singleLine = true,
                                autoCapitalize = false,
                                password = true,
                                submitLabel = "DONE",
                            ) { result ->
                                if (result is LightTextEditResult.Submitted) viewModel.setSpin(result.text)
                            }
                        },
                        onSignIn = viewModel::signIn,
                        onDemo = viewModel::useDemo,
                    )

                    Screen.Garage -> GarageContent(
                        vehicles = state.vehicles,
                        busy = state.busy,
                        onSelect = viewModel::selectVehicle,
                        onSignOut = viewModel::signOut,
                    )

                    Screen.Vehicle -> VehicleContent(
                        snapshot = state.snapshot,
                        busy = state.busy,
                        busyLabel = state.busyLabel,
                        notice = state.notice,
                        demo = state.session?.demo == true,
                        onRefresh = viewModel::refresh,
                        onControls = viewModel::openControls,
                        onLocation = viewModel::openLocation,
                        onSettings = viewModel::openSettings,
                    )

                    Screen.Controls -> ControlsContent(
                        snapshot = state.snapshot,
                        busy = state.busy,
                        busyLabel = state.busyLabel,
                        notice = state.notice,
                        onCommand = viewModel::run,
                        onBack = viewModel::openVehicle,
                    )

                    Screen.Location -> LocationContent(
                        snapshot = state.snapshot,
                        onBack = viewModel::openVehicle,
                    )

                    Screen.Settings -> SettingsContent(
                        state = state,
                        onChangeVehicle = viewModel::openGarage,
                        onRefresh = viewModel::refresh,
                        onSignOut = viewModel::signOut,
                        onBack = viewModel::openVehicle,
                    )
                }
            }

            state.error?.let { message ->
                LightFullscreenModal(
                    message = message,
                    onClose = viewModel::dismissError,
                )
            }
        }
    }
}

@Composable
private fun SetupContent(
    state: UiState,
    onEditEmail: () -> Unit,
    onEditPassword: () -> Unit,
    onEditSpin: () -> Unit,
    onSignIn: () -> Unit,
    onDemo: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LightTopBar(
            center = LightTopBarCenter.Text("VW REMOTE"),
            modifier = Modifier.padding(bottom = 0.5f.gridUnitsAsDp()),
        )
        LightScrollView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 1f.gridUnitsAsDp()),
        ) {
            LightText(
                text = "Your Volkswagen, without the feed.",
                variant = LightTextVariant.Heading,
                modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
            )
            LightText(
                text = "Sign in with the same myVW account you use on your phone. " +
                    "Credentials and session tokens are encrypted on this device and sent only to Volkswagen.",
                variant = LightTextVariant.Copy,
                lighten = true,
                modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
            )

            LightTextField(
                label = "Email",
                value = state.email,
                placeholder = "you@example.com",
                onClick = onEditEmail,
            )
            LightTextField(
                label = "Password",
                value = if (state.password.isBlank()) "" else "••••••••",
                placeholder = "VW password",
                onClick = onEditPassword,
                modifier = Modifier.padding(top = 0.75f.gridUnitsAsDp()),
            )
            LightTextField(
                label = "S-PIN",
                value = if (state.spin.isBlank()) "" else "••••",
                placeholder = "4-digit PIN",
                onClick = onEditSpin,
                modifier = Modifier.padding(top = 0.75f.gridUnitsAsDp()),
            )

            LightText(
                text = "US myVW accounts only. This is an unofficial client. Volkswagen has " +
                    "started blocking third-party token exchange on some accounts; if that happens " +
                    "the app will say so rather than guessing your password is wrong.",
                variant = LightTextVariant.Fine,
                lighten = true,
                modifier = Modifier.padding(top = 1.5f.gridUnitsAsDp(), bottom = 1f.gridUnitsAsDp()),
            )
            LightText(
                text = "No analytics. No ads. No data leaves the phone except VW API calls.",
                variant = LightTextVariant.Fine,
                lighten = true,
            )
        }
        LightBottomBar(
            items = listOf(
                LightBarButton.Text(text = "DEMO", onClick = onDemo),
                LightBarButton.Text(
                    text = if (state.busy) "SIGNING IN" else "SIGN IN",
                    enabled = state.canSignIn && !state.busy,
                    onClick = onSignIn,
                ),
            ),
        )
    }
}

@Composable
private fun GarageContent(
    vehicles: List<GarageVehicle>,
    busy: Boolean,
    onSelect: (String) -> Unit,
    onSignOut: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LightTopBar(center = LightTopBarCenter.Text("MY GARAGE"))
        LightScrollView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 1f.gridUnitsAsDp()),
        ) {
            LightText(
                text = "Choose a vehicle",
                variant = LightTextVariant.Heading,
                modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
            )
            if (vehicles.isEmpty()) {
                LightText(
                    text = "No vehicles are attached to this account.",
                    variant = LightTextVariant.Copy,
                    lighten = true,
                )
            }
            vehicles.forEach { vehicle ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .lightClickable(enabled = !busy) { onSelect(vehicle.vehicleId) }
                        .padding(vertical = 0.9f.gridUnitsAsDp()),
                ) {
                    LightText(text = vehicle.displayName, variant = LightTextVariant.Copy)
                    LightText(
                        text = listOf(vehicle.shortVin, vehicle.modelCode)
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                        variant = LightTextVariant.Detail,
                        lighten = true,
                    )
                }
            }
        }
        LightBottomBar(
            items = listOf(
                LightBarButton.Text(text = "SIGN OUT", onClick = onSignOut),
            ),
        )
    }
}

@Composable
private fun VehicleContent(
    snapshot: VehicleSnapshot?,
    busy: Boolean,
    busyLabel: String,
    notice: String?,
    demo: Boolean,
    onRefresh: () -> Unit,
    onControls: () -> Unit,
    onLocation: () -> Unit,
    onSettings: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LightTopBar(
            center = LightTopBarCenter.Text(snapshot?.name ?: "MY VW"),
            rightButton = LightBarButton.LightIcon(
                icon = LightIcons.REFRESH,
                onClick = onRefresh,
                enabled = !busy,
                contentDescription = "Refresh",
            ),
            modifier = Modifier.padding(bottom = 0.25f.gridUnitsAsDp()),
        )

        LightScrollView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 1f.gridUnitsAsDp()),
        ) {
            if (demo) {
                LightText(
                    text = "DEMO VEHICLE",
                    variant = LightTextVariant.Fine,
                    lighten = true,
                    modifier = Modifier.padding(bottom = 0.75f.gridUnitsAsDp()),
                )
            }
            if (snapshot == null) {
                LightText(
                    text = if (busy) busyLabel.ifBlank { "Contacting your VW…" } else "No vehicle data yet.",
                    variant = LightTextVariant.Copy,
                    lighten = true,
                    modifier = Modifier.padding(top = 1f.gridUnitsAsDp()),
                )
            } else {
                LightText(
                    text = lockLabel(snapshot.lockState),
                    variant = LightTextVariant.Subtitle,
                    modifier = Modifier.padding(bottom = 0.5f.gridUnitsAsDp()),
                )

                val energy = when {
                    snapshot.electric && snapshot.batteryPercent != null -> "${snapshot.batteryPercent}% battery"
                    snapshot.fuelPercent != null -> "${snapshot.fuelPercent}% fuel"
                    snapshot.batteryPercent != null -> "${snapshot.batteryPercent}% battery"
                    else -> "Energy unknown"
                }
                LightText(
                    text = energy,
                    variant = LightTextVariant.Heading,
                )
                if (snapshot.range != null) {
                    LightText(
                        text = "${snapshot.range} ${snapshot.rangeUnit} estimated range",
                        variant = LightTextVariant.Copy,
                        lighten = true,
                    )
                }

                Spacer(modifier = Modifier.height(1f.gridUnitsAsDp()))
                if (snapshot.electric) {
                    DetailRow(
                        "Charging",
                        when {
                            snapshot.charging && snapshot.chargeTargetPercent != null ->
                                "Charging to ${snapshot.chargeTargetPercent}%"
                            snapshot.charging -> "Charging"
                            snapshot.pluggedIn -> "Plugged in, not charging"
                            else -> "Not plugged in"
                        },
                    )
                }
                DetailRow(
                    "Climate",
                    if (snapshot.climateOn) {
                        listOfNotNull("On", snapshot.climateTarget).joinToString(" · ")
                    } else {
                        "Off"
                    },
                )
                DetailRow(
                    "Doors",
                    if (snapshot.openDoors.isEmpty()) "All closed" else snapshot.openDoors.joinToString(", "),
                )
                DetailRow(
                    "Windows",
                    if (snapshot.openWindows.isEmpty()) "All closed" else snapshot.openWindows.joinToString(", "),
                )
                snapshot.odometer?.let {
                    DetailRow("Odometer", "${formatNumber(it)} ${snapshot.odometerUnit}")
                }
                DetailRow("Updated", formatUpdated(snapshot.capturedAtMs))

                if (snapshot.lockState == LockState.Partial) {
                    LightText(
                        text = "Some doors report a different lock state. Check the car before driving.",
                        variant = LightTextVariant.Fine,
                        lighten = true,
                        modifier = Modifier.padding(top = 0.75f.gridUnitsAsDp()),
                    )
                }
            }

            if (busy && busyLabel.isNotBlank()) {
                LightText(
                    text = busyLabel,
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    modifier = Modifier.padding(top = 1f.gridUnitsAsDp()),
                )
            }
            notice?.let {
                LightText(
                    text = it,
                    variant = LightTextVariant.Detail,
                    modifier = Modifier.padding(top = 1f.gridUnitsAsDp()),
                )
            }
        }

        LightBottomBar(
            items = listOf(
                LightBarButton.LightIcon(
                    icon = LightIcons.REFRESH,
                    onClick = onRefresh,
                    enabled = !busy,
                    contentDescription = "Refresh",
                ),
                LightBarButton.LightIcon(
                    icon = LightIcons.MAP,
                    onClick = onLocation,
                    contentDescription = "Last parked location",
                ),
                LightBarButton.LightIcon(
                    icon = LightIcons.LIST,
                    onClick = onControls,
                    enabled = !busy,
                    contentDescription = "Controls",
                ),
                LightBarButton.LightIcon(
                    icon = LightIcons.SETTINGS,
                    onClick = onSettings,
                    contentDescription = "Settings",
                ),
            ),
        )
    }
}

@Composable
private fun ControlsContent(
    snapshot: VehicleSnapshot?,
    busy: Boolean,
    busyLabel: String,
    notice: String?,
    onCommand: (VwCommand) -> Unit,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LightTopBar(
            leftButton = LightBarButton.LightIcon(
                icon = LightIcons.BACK,
                onClick = onBack,
                contentDescription = "Back",
            ),
            center = LightTopBarCenter.Text("CONTROLS"),
        )
        LightScrollView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 1f.gridUnitsAsDp()),
        ) {
            LightText(
                text = snapshot?.name ?: "My VW",
                variant = LightTextVariant.Detail,
                lighten = true,
                modifier = Modifier.padding(bottom = 0.75f.gridUnitsAsDp()),
            )
            ActionRow("Lock", "Lock all doors", !busy) { onCommand(VwCommand.Lock) }
            ActionRow("Unlock", "Unlock all doors", !busy) { onCommand(VwCommand.Unlock) }
            ActionRow("Flash lights", "Find the car in a lot", !busy) { onCommand(VwCommand.FlashLights) }
            ActionRow("Honk", "Sound the horn once", !busy) { onCommand(VwCommand.Honk) }
            if (snapshot?.electric != false) {
                ActionRow(
                    if (snapshot?.charging == true) "Stop charging" else "Start charging",
                    "Remote charge control",
                    !busy,
                ) {
                    onCommand(if (snapshot?.charging == true) VwCommand.StopCharging else VwCommand.StartCharging)
                }
            }
            ActionRow(
                if (snapshot?.climateOn == true) "Stop climate" else "Start climate",
                "Pre-condition the cabin",
                !busy,
            ) {
                onCommand(if (snapshot?.climateOn == true) VwCommand.StopClimate else VwCommand.StartClimate)
            }

            if (busy && busyLabel.isNotBlank()) {
                LightText(
                    text = busyLabel,
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    modifier = Modifier.padding(top = 1f.gridUnitsAsDp()),
                )
            }
            notice?.let {
                LightText(
                    text = it,
                    variant = LightTextVariant.Detail,
                    modifier = Modifier.padding(top = 1f.gridUnitsAsDp()),
                )
            }
            LightText(
                text = "Commands use VW's remote service and can take 20–30 seconds to reach the car.",
                variant = LightTextVariant.Fine,
                lighten = true,
                modifier = Modifier.padding(top = 1.5f.gridUnitsAsDp()),
            )
        }
        LightBottomBar(
            items = listOf(
                LightBarButton.LightIcon(
                    icon = LightIcons.BACK,
                    onClick = onBack,
                    contentDescription = "Back",
                ),
            ),
        )
    }
}

@Composable
private fun LocationContent(
    snapshot: VehicleSnapshot?,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LightTopBar(
            leftButton = LightBarButton.LightIcon(
                icon = LightIcons.BACK,
                onClick = onBack,
                contentDescription = "Back",
            ),
            center = LightTopBarCenter.Text("LAST PARKED"),
        )
        LightScrollView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 1f.gridUnitsAsDp()),
        ) {
            val latitude = snapshot?.latitude
            val longitude = snapshot?.longitude
            if (latitude == null || longitude == null) {
                LightText(
                    text = "The car has not reported a location.",
                    variant = LightTextVariant.Copy,
                    lighten = true,
                )
            } else {
                LightText(
                    text = "%.5f, %.5f".format(latitude, longitude),
                    variant = LightTextVariant.Subtitle,
                )
                LightText(
                    text = formatUpdated(snapshot.locationAtMs ?: snapshot.capturedAtMs),
                    variant = LightTextVariant.Copy,
                    lighten = true,
                    modifier = Modifier.padding(top = 0.5f.gridUnitsAsDp()),
                )
                LightText(
                    text = "This phone has no map in this tool. The coordinates can be read aloud or written down.",
                    variant = LightTextVariant.Fine,
                    lighten = true,
                    modifier = Modifier.padding(top = 1.5f.gridUnitsAsDp()),
                )
            }
        }
        LightBottomBar(
            items = listOf(
                LightBarButton.LightIcon(
                    icon = LightIcons.BACK,
                    onClick = onBack,
                    contentDescription = "Back",
                ),
            ),
        )
    }
}

@Composable
private fun SettingsContent(
    state: UiState,
    onChangeVehicle: () -> Unit,
    onRefresh: () -> Unit,
    onSignOut: () -> Unit,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LightTopBar(
            leftButton = LightBarButton.LightIcon(
                icon = LightIcons.BACK,
                onClick = onBack,
                contentDescription = "Back",
            ),
            center = LightTopBarCenter.Text("SETTINGS"),
        )
        LightScrollView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 1f.gridUnitsAsDp()),
        ) {
            DetailRow("Account", state.session?.email ?: "Not signed in")
            DetailRow("Vehicle", state.session?.activeVehicle?.displayName ?: "None")
            DetailRow(
                "Mode",
                if (state.session?.demo == true) "Demo" else "US myVW / Car-Net",
            )

            SettingsRow("Change vehicle", onChangeVehicle)
            SettingsRow("Refresh now", onRefresh)
            SettingsRow("Sign out", onSignOut)

            LightText(
                text = "VW Remote is an unofficial open-source client. It is not affiliated with " +
                    "Volkswagen. Remote commands may fail or be delayed by VW's service. " +
                    "Never rely on this tool for safety-critical decisions.",
                variant = LightTextVariant.Fine,
                lighten = true,
                modifier = Modifier.padding(top = 1.5f.gridUnitsAsDp()),
            )
        }
        LightBottomBar(
            items = listOf(
                LightBarButton.LightIcon(
                    icon = LightIcons.BACK,
                    onClick = onBack,
                    contentDescription = "Back",
                ),
            ),
        )
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 0.45f.gridUnitsAsDp()),
    ) {
        LightText(
            text = label,
            variant = LightTextVariant.Detail,
            lighten = true,
            modifier = Modifier.weight(1f),
        )
        LightText(
            text = value,
            variant = LightTextVariant.Detail,
            align = TextAlign.End,
            modifier = Modifier.weight(1.6f),
        )
    }
}

@Composable
private fun ActionRow(
    label: String,
    detail: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 0.9f.gridUnitsAsDp()),
    ) {
        LightText(
            text = label,
            variant = LightTextVariant.Copy,
            lighten = !enabled,
        )
        LightText(
            text = detail,
            variant = LightTextVariant.Detail,
            lighten = true,
        )
    }
}

@Composable
private fun SettingsRow(label: String, onClick: () -> Unit) {
    LightText(
        text = label,
        variant = LightTextVariant.Copy,
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable(onClick = onClick)
            .padding(vertical = 0.9f.gridUnitsAsDp()),
    )
}

private val TIME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, h:mm a").withZone(ZoneId.systemDefault())

private fun formatUpdated(timestampMs: Long?): String {
    if (timestampMs == null || timestampMs <= 0) return "Never"
    val ageMs = System.currentTimeMillis() - timestampMs
    return when {
        ageMs < 60_000 -> "Just now"
        ageMs < 60 * 60_000 -> "${ageMs / 60_000} min ago"
        ageMs < 24 * 60 * 60_000 -> "${ageMs / (60 * 60_000)} hr ago"
        else -> TIME_FORMAT.format(Instant.ofEpochMilli(timestampMs))
    }
}

private fun formatNumber(value: Int): String =
    value.toString().reversed().chunked(3).joinToString(",").reversed()
