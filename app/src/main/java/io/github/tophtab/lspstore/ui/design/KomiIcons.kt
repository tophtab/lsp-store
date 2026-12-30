package io.github.tophtab.lspstore.ui.design

import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * The 32 icons previously pulled from `material-icons-extended`, kept inline so
 * debug builds and R8 do not process 12,000+ unused icon classes.
 */
private fun materialVector(
    name: String,
    pathData: String,
    autoMirror: Boolean = false,
): ImageVector =
    ImageVector
        .Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
            autoMirror = autoMirror,
        ).addPath(
            pathData = PathParser().parsePathString(pathData).toNodes(),
            fill = SolidColor(Color.Black),
        ).build()

private val openInNewIcon by lazy {
    materialVector(
        "AutoMirrored.Filled.OpenInNew",
        "M19,19H5V5h7V3H5c-1.11,0,-2,0.9,-2,2v14c0,1.1,0.89,2,2,2h14c1.1,0,2,-0.9,2,-2v-7h-2v7ZM14,3v2h3.59l-9.83,9.83l1.41,1.41L19,6.41V10h2V3h-7Z",
        autoMirror = true,
    )
}
private val appsIcon by lazy {
    materialVector(
        "Filled.Apps",
        "M4,8h4L8,4L4,4v4ZM10,20h4v-4h-4v4ZM4,20h4v-4L4,16v4ZM4,14h4v-4L4,10v4ZM10,14h4v-4h-4v4ZM16,4v4h4L20,4h-4ZM10,8h4L14,4h-4v4ZM16,14h4v-4h-4v4ZM16,20h4v-4h-4v4Z",
    )
}
private val blockIcon by lazy {
    materialVector(
        "Filled.Block",
        "M12,2C6.48,2,2,6.48,2,12s4.48,10,10,10s10,-4.48,10,-10S17.52,2,12,2ZM4,12c0,-4.42,3.58,-8,8,-8c1.85,0,3.55,0.63,4.9,1.69L5.69,16.9C4.63,15.55,4,13.85,4,12ZM12,20c-1.85,0,-3.55,-0.63,-4.9,-1.69L18.31,7.1C19.37,8.45,20,10.15,20,12c0,4.42,-3.58,8,-8,8Z",
    )
}
private val contentCopyIcon by lazy {
    materialVector(
        "Filled.ContentCopy",
        "M16,1H4c-1.1,0,-2,0.9,-2,2v14h2V3h12V1ZM19,5H8c-1.1,0,-2,0.9,-2,2v14c0,1.1,0.9,2,2,2h11c1.1,0,2,-0.9,2,-2V7c0,-1.1,-0.9,-2,-2,-2ZM19,21H8V7h11v14Z",
    )
}
private val downloadFilledIcon by lazy {
    materialVector("Filled.Download", "M5,20h14v-2H5V20ZM19,9h-4V3H9v6H5l7,7L19,9Z")
}
private val expandLessIcon by lazy {
    materialVector("Filled.ExpandLess", "M12,8l-6,6l1.41,1.41L12,10.83l4.59,4.58L18,14Z")
}
private val expandMoreIcon by lazy {
    materialVector("Filled.ExpandMore", "M16.59,8.59L12,13.17L7.41,8.59L6,10l6,6l6,-6Z")
}
private val exploreFilledIcon by lazy {
    materialVector(
        "Filled.Explore",
        "M12,10.9c-0.61,0,-1.1,0.49,-1.1,1.1s0.49,1.1,1.1,1.1c0.61,0,1.1,-0.49,1.1,-1.1s-0.49,-1.1,-1.1,-1.1ZM12,2C6.48,2,2,6.48,2,12s4.48,10,10,10s10,-4.48,10,-10S17.52,2,12,2ZM14.19,14.19L6,18l3.81,-8.19L18,6l-3.81,8.19Z",
    )
}
private val extensionIcon by lazy {
    materialVector(
        "Filled.Extension",
        "M20.5,11H19V7c0,-1.1,-0.9,-2,-2,-2h-4V3.5C13,2.12,11.88,1,10.5,1S8,2.12,8,3.5V5H4c-1.1,0,-1.99,0.9,-1.99,2v3.8H3.5c1.49,0,2.7,1.21,2.7,2.7s-1.21,2.7,-2.7,2.7H2V20c0,1.1,0.9,2,2,2h3.8v-1.5c0,-1.49,1.21,-2.7,2.7,-2.7c1.49,0,2.7,1.21,2.7,2.7V22H17c1.1,0,2,-0.9,2,-2v-4h1.5c1.38,0,2.5,-1.12,2.5,-2.5S21.88,11,20.5,11Z",
    )
}
private val historyFilledIcon by lazy {
    materialVector(
        "Filled.History",
        "M13,3c-4.97,0,-9,4.03,-9,9L1,12l3.89,3.89l0.07,0.14L9,12L6,12c0,-3.87,3.13,-7,7,-7s7,3.13,7,7s-3.13,7,-7,7c-1.93,0,-3.68,-0.79,-4.94,-2.06l-1.42,1.42C8.27,19.99,10.51,21,13,21c4.97,0,9,-4.03,9,-9s-4.03,-9,-9,-9ZM12,8v5l4.28,2.54l0.72,-1.21l-3.5,-2.08L13.5,8L12,8Z",
    )
}
private val linkIcon by lazy {
    materialVector(
        "Filled.Link",
        "M3.9,12c0,-1.71,1.39,-3.1,3.1,-3.1h4L11,7L7,7c-2.76,0,-5,2.24,-5,5s2.24,5,5,5h4v-1.9L7,15.1c-1.71,0,-3.1,-1.39,-3.1,-3.1ZM8,13h8v-2L8,11v2ZM17,7h-4v1.9h4c1.71,0,3.1,1.39,3.1,3.1s-1.39,3.1,-3.1,3.1h-4L13,17h4c2.76,0,5,-2.24,5,-5s-2.24,-5,-5,-5Z",
    )
}
private val linkOffIcon by lazy {
    materialVector(
        "Filled.LinkOff",
        "M17,7h-4v1.9h4c1.71,0,3.1,1.39,3.1,3.1c0,1.43,-0.98,2.63,-2.31,2.98l1.46,1.46C20.88,15.61,22,13.95,22,12c0,-2.76,-2.24,-5,-5,-5ZM16,11h-2.19l2,2L16,13ZM2,4.27l3.11,3.11C3.29,8.12,2,9.91,2,12c0,2.76,2.24,5,5,5h4v-1.9L7,15.1c-1.71,0,-3.1,-1.39,-3.1,-3.1c0,-1.59,1.21,-2.9,2.76,-3.07L8.73,11L8,11v2h2.73L13,15.27L13,17h1.73l4.01,4L20,19.74L3.27,3L2,4.27Z",
    )
}
private val openInBrowserIcon by lazy {
    materialVector(
        "Filled.OpenInBrowser",
        "M19,4L5,4c-1.11,0,-2,0.9,-2,2v12c0,1.1,0.89,2,2,2h4v-2L5,18L5,8h14v10h-4v2h4c1.1,0,2,-0.9,2,-2L21,6c0,-1.1,-0.89,-2,-2,-2ZM12,10l-4,4h3v6h2v-6h3l-4,-4Z",
    )
}
private val radioButtonCheckedIcon by lazy {
    materialVector(
        "Filled.RadioButtonChecked",
        "M12,7c-2.76,0,-5,2.24,-5,5s2.24,5,5,5s5,-2.24,5,-5s-2.24,-5,-5,-5ZM12,2C6.48,2,2,6.48,2,12s4.48,10,10,10s10,-4.48,10,-10S17.52,2,12,2ZM12,20c-4.42,0,-8,-3.58,-8,-8s3.58,-8,8,-8s8,3.58,8,8s-3.58,8,-8,8Z",
    )
}
private val radioButtonUncheckedIcon by lazy {
    materialVector(
        "Filled.RadioButtonUnchecked",
        "M12,2C6.48,2,2,6.48,2,12s4.48,10,10,10s10,-4.48,10,-10S17.52,2,12,2ZM12,20c-4.42,0,-8,-3.58,-8,-8s3.58,-8,8,-8s8,3.58,8,8s-3.58,8,-8,8Z",
    )
}
private val scienceIcon by lazy {
    materialVector(
        "Filled.Science",
        "M19.8,18.4L14,10.67V6.5l1.35,-1.69C15.61,4.48,15.38,4,14.96,4H9.04C8.62,4,8.39,4.48,8.65,4.81L10,6.5v4.17L4.2,18.4C3.71,19.06,4.18,20,5,20h14C19.82,20,20.29,19.06,19.8,18.4Z",
    )
}
private val skipNextIcon by lazy {
    materialVector("Filled.SkipNext", "M6,18l8.5,-6L6,6v12ZM16,6v12h2V6h-2Z")
}
private val smartphoneIcon by lazy {
    materialVector(
        "Filled.Smartphone",
        "M17,1.01L7,1c-1.1,0,-2,0.9,-2,2v18c0,1.1,0.9,2,2,2h10c1.1,0,2,-0.9,2,-2V3c0,-1.1,-0.9,-1.99,-2,-1.99ZM17,19H7V5h10v14Z",
    )
}
private val stopIcon by lazy {
    materialVector("Filled.Stop", "M6,6h12v12H6Z")
}
private val storefrontIcon by lazy {
    materialVector(
        "Filled.Storefront",
        "M21.9,8.89l-1.05,-4.37c-0.22,-0.9,-1,-1.52,-1.91,-1.52H5.05C4.15,3,3.36,3.63,3.15,4.52L2.1,8.89c-0.24,1.02,-0.02,2.06,0.62,2.88C2.8,11.88,2.91,11.96,3,12.06V19c0,1.1,0.9,2,2,2h14c1.1,0,2,-0.9,2,-2v-6.94c0.09,-0.09,0.2,-0.18,0.28,-0.28C21.92,10.96,22.15,9.91,21.9,8.89ZM18.91,4.99l1.05,4.37c0.1,0.42,0.01,0.84,-0.25,1.17C19.57,10.71,19.27,11,18.77,11c-0.61,0,-1.14,-0.49,-1.21,-1.14L16.98,5L18.91,4.99ZM13,5h1.96l0.54,4.52c0.05,0.39,-0.07,0.78,-0.33,1.07C14.95,10.85,14.63,11,14.22,11C13.55,11,13,10.41,13,9.69V5ZM8.49,9.52L9.04,5H11v4.69C11,10.41,10.45,11,9.71,11c-0.34,0,-0.65,-0.15,-0.89,-0.41C8.57,10.3,8.45,9.91,8.49,9.52ZM4.04,9.36L5.05,5h1.97L6.44,9.86C6.36,10.51,5.84,11,5.23,11c-0.49,0,-0.8,-0.29,-0.93,-0.47C4.03,10.21,3.94,9.78,4.04,9.36ZM5,19v-6.03C5.08,12.98,5.15,13,5.23,13c0.87,0,1.66,-0.36,2.24,-0.95c0.6,0.6,1.4,0.95,2.31,0.95c0.87,0,1.65,-0.36,2.23,-0.93c0.59,0.57,1.39,0.93,2.29,0.93c0.84,0,1.64,-0.35,2.24,-0.95c0.58,0.59,1.37,0.95,2.24,0.95c0.08,0,0.15,-0.02,0.23,-0.03V19H5Z",
    )
}
private val systemUpdateIcon by lazy {
    materialVector(
        "Filled.SystemUpdate",
        "M17,1.01L7,1c-1.1,0,-2,0.9,-2,2v18c0,1.1,0.9,2,2,2h10c1.1,0,2,-0.9,2,-2L19,3c0,-1.1,-0.9,-1.99,-2,-1.99ZM17,19L7,19L7,5h10v14ZM16,13h-3L13,8h-2v5L8,13l4,4l4,-4Z",
    )
}
private val tuneIcon by lazy {
    materialVector(
        "Filled.Tune",
        "M3,17v2h6v-2L3,17ZM3,5v2h10L13,5L3,5ZM13,21v-2h8v-2h-8v-2h-2v6h2ZM7,9v2L3,11v2h4v2h2L9,9L7,9ZM21,13v-2L11,11v2h10ZM15,9h2L17,7h4L21,5h-4L17,3h-2v6Z",
    )
}
private val unfoldMoreIcon by lazy {
    materialVector(
        "Filled.UnfoldMore",
        "M12,5.83L15.17,9l1.41,-1.41L12,3L7.41,7.59L8.83,9L12,5.83ZM12,18.17L8.83,15l-1.41,1.41L12,21l4.59,-4.59L15.17,15L12,18.17Z",
    )
}
private val updateDisabledIcon by lazy {
    materialVector(
        "Filled.UpdateDisabled",
        "M8.67,5.84L7.22,4.39C8.6,3.51,10.24,3,12,3c2.74,0,5.19,1.23,6.84,3.16L21,4v6h-6l2.41,-2.41C16.12,6.02,14.18,5,12,5C10.8,5,9.66,5.31,8.67,5.84ZM13,7h-2v1.17l2,2V7ZM19.78,22.61l-3,-3C15.39,20.48,13.76,21,12,21c-4.97,0,-9,-4.03,-9,-9c0,-1.76,0.51,-3.4,1.39,-4.78L1.39,4.22l1.41,-1.41l18.38,18.38L19.78,22.61ZM15.32,18.15L5.84,8.67C5.31,9.66,5,10.8,5,12c0,3.86,3.14,7,7,7C13.2,19,14.34,18.69,15.32,18.15ZM20.94,13h-2.02c-0.12,0.83,-0.39,1.61,-0.77,2.32l1.47,1.47C20.32,15.67,20.79,14.38,20.94,13Z",
    )
}
private val warningAmberIcon by lazy {
    materialVector(
        "Filled.WarningAmber",
        "M12,5.99L19.53,19H4.47L12,5.99M12,2L1,21h22L12,2L12,2ZM13,16l-2,0l0,2l2,0ZM13,10l-2,0l0,5l2,0Z",
    )
}
private val downloadOutlinedIcon by lazy {
    materialVector(
        "Outlined.Download",
        "M19,9h-4L15,3L9,3v6L5,9l7,7l7,-7ZM11,11L11,5h2v6h1.17L12,13.17L9.83,11L11,11ZM5,18h14v2L5,20Z",
    )
}
private val exploreOutlinedIcon by lazy {
    materialVector(
        "Outlined.Explore",
        "M12,2C6.48,2,2,6.48,2,12s4.48,10,10,10s10,-4.48,10,-10S17.52,2,12,2ZM12,20c-4.41,0,-8,-3.59,-8,-8s3.59,-8,8,-8s8,3.59,8,8s-3.59,8,-8,8ZM6.5,17.5l7.51,-3.49L17.5,6.5L9.99,9.99L6.5,17.5ZM12,10.9c0.61,0,1.1,0.49,1.1,1.1s-0.49,1.1,-1.1,1.1s-1.1,-0.49,-1.1,-1.1s0.49,-1.1,1.1,-1.1Z",
    )
}
private val historyOutlinedIcon by lazy {
    materialVector(
        "Outlined.History",
        "M13,3c-4.97,0,-9,4.03,-9,9L1,12l3.89,3.89l0.07,0.14L9,12L6,12c0,-3.87,3.13,-7,7,-7s7,3.13,7,7s-3.13,7,-7,7c-1.93,0,-3.68,-0.79,-4.94,-2.06l-1.42,1.42C8.27,19.99,10.51,21,13,21c4.97,0,9,-4.03,9,-9s-4.03,-9,-9,-9ZM12,8v5l4.25,2.52l0.77,-1.28l-3.52,-2.09L13.5,8Z",
    )
}
private val scheduleOutlinedIcon by lazy {
    materialVector(
        "Outlined.Schedule",
        "M11.99,2C6.47,2,2,6.48,2,12s4.47,10,9.99,10C17.52,22,22,17.52,22,12S17.52,2,11.99,2ZM12,20c-4.42,0,-8,-3.58,-8,-8s3.58,-8,8,-8s8,3.58,8,8s-3.58,8,-8,8ZM12.5,7L11,7v6l5.25,3.15l0.75,-1.23l-4.5,-2.67Z",
    )
}
private val translateOutlinedIcon by lazy {
    materialVector(
        "Outlined.Translate",
        "M12.87,15.07l-2.54,-2.51l0.03,-0.03c1.74,-1.94,2.98,-4.17,3.71,-6.53L17,6L17,4h-7L10,2L8,2v2L1,4v1.99h11.17C11.5,7.92,10.44,9.75,9,11.35C8.07,10.32,7.3,9.19,6.69,8h-2c0.73,1.63,1.73,3.17,2.98,4.56l-5.09,5.02L4,19l5,-5l3.11,3.11l0.76,-2.04ZM18.5,10h-2L12,22h2l1.12,-3h4.75L21,22h2l-4.5,-12ZM15.88,17l1.62,-4.33L19.12,17h-3.24Z",
    )
}

internal val Icons.AutoMirrored.Filled.OpenInNew: ImageVector get() = openInNewIcon
internal val Icons.Filled.Apps: ImageVector get() = appsIcon
internal val Icons.Filled.Block: ImageVector get() = blockIcon
internal val Icons.Filled.ContentCopy: ImageVector get() = contentCopyIcon
internal val Icons.Filled.Download: ImageVector get() = downloadFilledIcon
internal val Icons.Filled.ExpandLess: ImageVector get() = expandLessIcon
internal val Icons.Filled.ExpandMore: ImageVector get() = expandMoreIcon
internal val Icons.Filled.Explore: ImageVector get() = exploreFilledIcon
internal val Icons.Filled.Extension: ImageVector get() = extensionIcon
internal val Icons.Filled.History: ImageVector get() = historyFilledIcon
internal val Icons.Filled.Link: ImageVector get() = linkIcon
internal val Icons.Filled.LinkOff: ImageVector get() = linkOffIcon
internal val Icons.Filled.OpenInBrowser: ImageVector get() = openInBrowserIcon
internal val Icons.Filled.RadioButtonChecked: ImageVector get() = radioButtonCheckedIcon
internal val Icons.Filled.RadioButtonUnchecked: ImageVector get() = radioButtonUncheckedIcon
internal val Icons.Filled.Restore: ImageVector get() = historyFilledIcon
internal val Icons.Filled.Science: ImageVector get() = scienceIcon
internal val Icons.Filled.SkipNext: ImageVector get() = skipNextIcon
internal val Icons.Filled.Smartphone: ImageVector get() = smartphoneIcon
internal val Icons.Filled.Stop: ImageVector get() = stopIcon
internal val Icons.Filled.Storefront: ImageVector get() = storefrontIcon
internal val Icons.Filled.SystemUpdate: ImageVector get() = systemUpdateIcon
internal val Icons.Filled.Tune: ImageVector get() = tuneIcon
internal val Icons.Filled.UnfoldMore: ImageVector get() = unfoldMoreIcon
internal val Icons.Filled.UpdateDisabled: ImageVector get() = updateDisabledIcon
internal val Icons.Filled.WarningAmber: ImageVector get() = warningAmberIcon
internal val Icons.Outlined.Apps: ImageVector get() = appsIcon
internal val Icons.Outlined.Download: ImageVector get() = downloadOutlinedIcon
internal val Icons.Outlined.Explore: ImageVector get() = exploreOutlinedIcon
internal val Icons.Outlined.History: ImageVector get() = historyOutlinedIcon
internal val Icons.Outlined.Schedule: ImageVector get() = scheduleOutlinedIcon
internal val Icons.Outlined.Storefront: ImageVector get() = storefrontIcon
internal val Icons.Outlined.Translate: ImageVector get() = translateOutlinedIcon
