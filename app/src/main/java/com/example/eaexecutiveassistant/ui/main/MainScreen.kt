package com.example.eaexecutiveassistant.ui.main

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

@Composable
fun MainScreen(data: List<String>) {
    LazyColumn {
        items(data) { item ->
            Text(text = "Hello $item!")
        }
    }
}
