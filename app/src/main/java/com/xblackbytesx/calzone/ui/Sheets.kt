package com.xblackbytesx.calzone.ui

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable

/**
 * A sheet that is open in full or gone, never halfway. The set names every
 * value the sheet may take: without `Hidden` (where it starts) or
 * `Expanded` the call throws as the sheet opens. `SheetsTest` makes one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberFullSheetState(): SheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
