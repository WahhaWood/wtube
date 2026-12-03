package dev.wahha.wtube.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import dev.wahha.wtube.ui.video.ImmersiveDialog

/**
 * The app's bottom sheet: the sheet color of the theme, and over the fullscreen video the system bars stay
 * hidden in the sheet's own window too ([ImmersiveDialog]), which a sheet of its own would forget.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismissRequest, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        ImmersiveDialog()
        content()
    }
}
