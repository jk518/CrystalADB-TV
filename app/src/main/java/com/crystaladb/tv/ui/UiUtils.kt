package com.crystaladb.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

@Composable
fun BackHandlerIfNeeded(onBack: () -> Unit) {
    BackHandler(enabled = true, onBack = onBack)
}
