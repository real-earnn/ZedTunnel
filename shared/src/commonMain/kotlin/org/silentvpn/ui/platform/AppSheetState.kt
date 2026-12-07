@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.silentvpn.ui.platform

import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable

@Composable
expect fun rememberAppSheetState(): SheetState
